package com.metrokeyboard.engine

import java.time.Instant
import java.time.ZoneId
import kotlin.math.sqrt

/**
 * Typing statistics: counts only, never text. All-time totals, one bucket per day for the last
 * [KEEP_DAYS] days (the bar chart, "today"), the day streak and the milestones reached.
 *
 * [InputLogic] decides what happened (it calls [add] while the field is not incognito and the
 * setting is on); this class only adds up, rolls the days over and persists as a small versioned
 * text file ([serialize] / [deserialize]). Not thread-safe by design beyond the [Synchronized]
 * methods: the keyboard writes on the UI thread, the settings page reads there too.
 */
class TypingStats(
    /** milliseconds since the epoch (tests set their own) */
    var clock: () -> Long = { System.currentTimeMillis() },
    /** the zone that decides where a day ends */
    var zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    /**
     * What is counted. [key] is the name in the file (never change one: old files are read by it).
     */
    enum class Stat(val key: String, val isWord: Boolean = false) {
        // --- words, by how they got into the text. Each finished word counts once, by the way it was finished.
        /** a word typed letter by letter (with or without its autocorrection) and finished with space, punctuation or enter */
        WORDS_TAPPED("w_tap", true),
        /** a word picked from the suggestion bar that differs from what was typed: a completion, a correction or a next-word prediction */
        WORDS_SUGGESTED("w_sug", true),
        /** a flowed (shape-written) word that stayed in the text (one backspace that removes it un-counts nothing: it never counted) */
        WORDS_FLOW("w_flow", true),
        /** a word typed on the T9 phone keypad */
        WORDS_T9("w_t9", true),
        /** words of dictated text (each committed phrase, split at blanks) */
        WORDS_VOICE("w_voice", true),
        /** words of the phrases that text shortcuts expanded to */
        WORDS_SHORTCUT("w_short", true),

        /** characters typed: letters of finished words as inserted, plus spaces, punctuation, line breaks and emoji (no voice, no pastes) */
        CHARS("chars"),

        // --- keystrokes saved (key presses a plain full keyboard would have needed, minus the ones made)
        /** picks: word length − letters typed before the pick (the pick's tap stands for the space it inserts) */
        SAVED_SUGGESTION("s_sug"),
        /** Word Flow: word length − 1 (one gesture instead of a tap per letter) */
        SAVED_FLOW("s_flow"),
        /** T9: key presses multi-tap needs for the word ([T9.multiTapPresses]) − T9 key presses (digits + "next") */
        SAVED_T9("s_t9"),
        /** shortcuts: phrase length − trigger length */
        SAVED_SHORTCUT("s_short"),

        /** total length of the Word Flow traces of decoded gestures, in micrometres on the screen */
        FLOW_DISTANCE_UM("flow_um"),
        /** text shortcuts expanded (by space or by a pick) */
        SHORTCUTS("shortcuts"),

        /** words the keyboard corrected at a word end (its own correction or tinyfix's) */
        AUTOCORRECTIONS("corr"),
        /** fixes the sentence pass applied (tinyfix with the words around them) */
        SENTENCE_FIXES("pass"),
        /** corrections (either kind) the user undid with backspace right after */
        CORRECTIONS_UNDONE("undone"),

        /** time the voice panel was listening, milliseconds */
        VOICE_MS("voice_ms"),
        /** emoji inserted from the emoji panel */
        EMOJI("emoji"),
        /** clips pasted from the clipboard chip, panel or the editing panel */
        PASTES("pastes"),

        /**
         * Active typing time, milliseconds: the time between two key presses (or picks, gestures),
         * counted only when they are at most [PAUSE_MS] apart. Typing speed = [CHARS] / 5 per minute of it.
         */
        ACTIVE_MS("active_ms"),
    }

    class Counts {
        val v = LongArray(Stat.entries.size)
        operator fun get(s: Stat) = v[s.ordinal]
        operator fun set(s: Stat, n: Long) { v[s.ordinal] = n }
        fun isEmpty() = v.all { it == 0L }

        val words: Long get() = Stat.entries.filter { it.isWord }.sumOf { this[it] }
        val saved: Long get() = this[Stat.SAVED_SUGGESTION] + this[Stat.SAVED_FLOW] + this[Stat.SAVED_T9] + this[Stat.SAVED_SHORTCUT]
        /** corrections that stayed: word-end corrections and sentence fixes, minus the undone ones */
        val correctionsKept: Long get() = maxOf(0L, this[Stat.AUTOCORRECTIONS] + this[Stat.SENTENCE_FIXES] - this[Stat.CORRECTIONS_UNDONE])

        /** words per minute (5 characters = 1 word) over active typing time; null under a minute of it */
        val wpm: Double? get() {
            val ms = this[Stat.ACTIVE_MS]
            if (ms < MIN_SPEED_MS) return null
            return this[Stat.CHARS] / 5.0 / (ms / 60_000.0)
        }

        internal fun serialize(): String = Stat.entries.filter { this[it] != 0L }.joinToString(" ") { "${it.key}=${this[it]}" }

        internal fun read(fields: List<String>) {
            for (f in fields) {
                val eq = f.indexOf('=')
                if (eq <= 0) continue
                val stat = BY_KEY[f.substring(0, eq)] ?: continue   // a newer version's stat: ignored
                f.substring(eq + 1).toLongOrNull()?.let { this[stat] = it }
            }
        }
    }

    val total = Counts()
    /** epoch day -> that day's counts, the last [KEEP_DAYS] days only */
    private val days = java.util.TreeMap<Long, Counts>()
    /** the day counting started (first use, or the last reset) */
    var since: Long = -1
        private set
    private var streak = 0
    private var streakDay = Long.MIN_VALUE
    var bestStreak = 0
        private set
    /** milestone id -> the epoch day it was reached */
    private val reached = LinkedHashMap<String, Long>()
    /** the last key press, for [Stat.ACTIVE_MS] (not saved: a restart starts a new burst) */
    private var lastActivity = 0L

    /** set when something changed since the last [serialize] */
    var dirty = false
        private set
    /** called when the stats go from clean to dirty (the keyboard schedules a save) */
    var onDirty: (() -> Unit)? = null

    fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    @Synchronized
    fun add(stat: Stat, n: Long) {
        if (n == 0L) return
        val day = today()
        if (since < 0) since = day
        total[stat] = total[stat] + n
        val d = days.getOrPut(day) { Counts() }
        d[stat] = d[stat] + n
        trim(day)
        if (stat.isWord && n > 0) markActive(day)
        touch()
    }

    /** a key press (tap, pick, gesture) at [now]: extends the active typing time when the last one was recent */
    @Synchronized
    fun activity(now: Long = clock()) {
        val gap = now - lastActivity
        lastActivity = now
        if (gap in 1..PAUSE_MS) add(Stat.ACTIVE_MS, gap)
    }

    private fun markActive(day: Long) {
        if (streakDay == day) return
        streak = if (streakDay == day - 1) streak + 1 else 1
        streakDay = day
        if (streak > bestStreak) bestStreak = streak
    }

    /** days in a row with at least one word, up to today (or yesterday, while nothing is typed today yet) */
    @Synchronized
    fun currentStreak(): Int = if (streakDay >= today() - 1) streak else 0

    private fun trim(today: Long) {
        while (days.isNotEmpty() && days.firstKey() <= today - KEEP_DAYS) days.pollFirstEntry()
    }

    private fun touch() {
        if (!dirty) { dirty = true; onDirty?.invoke() }
    }

    @Synchronized
    fun day(epochDay: Long): Counts = days[epochDay] ?: Counts()

    /** the last [n] days, oldest first, today last (days without typing are empty counts) */
    @Synchronized
    fun lastDays(n: Int = KEEP_DAYS): List<Pair<Long, Counts>> {
        val t = today()
        return (n - 1 downTo 0).map { t - it to (days[t - it] ?: Counts()) }
    }

    // ------------------------------------------------------------------ milestones

    @Synchronized
    fun reachedOn(id: String): Long? = reached[id]

    /**
     * Milestones whose target was just reached (not reached before): they are stored as reached
     * today and returned, in [Milestones.all] order.
     */
    @Synchronized
    fun checkMilestones(): List<Milestone> {
        val out = ArrayList<Milestone>()
        for (m in Milestones.all) {
            if (m.id in reached) continue
            if (m.value(this) >= m.target) {
                reached[m.id] = today()
                out += m
            }
        }
        if (out.isNotEmpty()) touch()
        return out
    }

    // ------------------------------------------------------------------ persistence

    @Synchronized
    fun reset() {
        total.v.fill(0)
        days.clear()
        reached.clear()
        streak = 0
        streakDay = Long.MIN_VALUE
        bestStreak = 0
        since = today()
        lastActivity = 0
        dirty = true
    }

    @Synchronized
    fun serialize(): String {
        dirty = false
        trim(today())
        val sb = StringBuilder("$HEADER $VERSION\n")
        sb.append("since ").append(since).append('\n')
        sb.append("streak ").append(streak).append(' ').append(streakDay).append(' ').append(bestStreak).append('\n')
        sb.append("total ").append(total.serialize()).append('\n')
        for ((d, c) in days) if (!c.isEmpty()) sb.append("day ").append(d).append(' ').append(c.serialize()).append('\n')
        for ((id, d) in reached) sb.append("milestone ").append(id).append(' ').append(d).append('\n')
        return sb.toString()
    }

    /** reads a file written by [serialize]; lines it doesn't know are skipped, a foreign file reads as nothing */
    @Synchronized
    fun deserialize(text: String) {
        val lines = text.lines()
        val head = lines.firstOrNull()?.split(' ') ?: return
        if (head.size != 2 || head[0] != HEADER || (head[1].toIntOrNull() ?: return) < 1) return
        for (line in lines.drop(1)) {
            val f = line.trim().split(' ').filter { it.isNotEmpty() }
            if (f.isEmpty()) continue
            when (f[0]) {
                "since" -> f.getOrNull(1)?.toLongOrNull()?.let { since = it }
                "streak" -> if (f.size >= 4) {
                    streak = f[1].toIntOrNull() ?: 0
                    streakDay = f[2].toLongOrNull() ?: Long.MIN_VALUE
                    bestStreak = f[3].toIntOrNull() ?: 0
                }
                "total" -> total.read(f.drop(1))
                "day" -> f.getOrNull(1)?.toLongOrNull()?.let { d -> days.getOrPut(d) { Counts() }.read(f.drop(2)) }
                "milestone" -> if (f.size >= 3) f[2].toLongOrNull()?.let { reached[f[1]] = it }
            }
        }
        trim(today())
        dirty = false
    }

    companion object {
        const val HEADER = "metro-typing-stats"
        const val VERSION = 1
        /** days kept one by one (the bar chart) */
        const val KEEP_DAYS = 30
        /** a longer gap between two key presses is a pause, not typing time */
        const val PAUSE_MS = 5_000L
        /** the typing speed is shown after this much active typing */
        const val MIN_SPEED_MS = 60_000L

        private val BY_KEY = Stat.entries.associateBy { it.key }

        /**
         * The physical length of a finger trace, in micrometres: pixel steps turned into inches with
         * the screen's horizontal and vertical density ([xdpi], [ydpi] pixels per inch).
         */
        fun traceMicrometres(xs: FloatArray, ys: FloatArray, count: Int, xdpi: Float, ydpi: Float): Long {
            if (count < 2 || xdpi <= 0f || ydpi <= 0f) return 0
            var inches = 0.0
            for (i in 1 until count) {
                val dx = (xs[i] - xs[i - 1]) / xdpi.toDouble()
                val dy = (ys[i] - ys[i - 1]) / ydpi.toDouble()
                inches += sqrt(dx * dx + dy * dy)
            }
            return (inches * 25_400.0).toLong()
        }

        /** words in dictated or expanded text: blank-separated runs with a letter or digit */
        fun wordCount(text: String): Int = text.split(' ', '\n', '\t').count { w -> w.any { it.isLetterOrDigit() } }
    }
}

/**
 * A tiered achievement: reached when [value] of the stats is at least [target].
 * [title] and [description] are UI text (lowercase, like the rest of the app).
 */
class Milestone(
    val id: String,
    val title: String,
    val description: String,
    val target: Long,
    /** what [target] counts, as the stats page writes it (distances: micrometres) */
    val kind: Kind = Kind.COUNT,
    val value: (TypingStats) -> Long,
) {
    enum class Kind { COUNT, DISTANCE_UM, DAYS }

    /** 0..1 */
    fun progress(s: TypingStats): Float = (value(s).toDouble() / target).coerceIn(0.0, 1.0).toFloat()
}

object Milestones {
    private fun words(target: Long, title: String) =
        Milestone("words_$target", title, "type ${StatsFormat.count(target)} words", target) { it.total.words }

    private fun distance(id: String, metres: Double, title: String, what: String) =
        Milestone(id, title, "flow $what with your finger", (metres * 1_000_000).toLong(), Milestone.Kind.DISTANCE_UM) { it.total[TypingStats.Stat.FLOW_DISTANCE_UM] }

    private fun saved(target: Long, title: String) =
        Milestone("saved_$target", title, "save ${StatsFormat.count(target)} keystrokes", target) { it.total.saved }

    private fun streak(days: Long, title: String) =
        Milestone("streak_$days", title, "type on $days days in a row", days, Milestone.Kind.DAYS) { it.bestStreak.toLong() }

    private fun stat(id: String, title: String, description: String, target: Long, stat: TypingStats.Stat) =
        Milestone(id, title, description, target) { it.total[stat] }

    val all: List<Milestone> = listOf(
        words(100, "first steps"),
        words(1_000, "wordsmith"),
        words(10_000, "storyteller"),
        words(100_000, "novelist"),
        distance("flow_1m", 1.0, "first metre", "1 m"),
        distance("flow_10m", 10.0, "finger runner", "10 m"),
        distance("flow_100m", 100.0, "sprinter", "100 m"),
        distance("flow_1km", 1_000.0, "marathon finger", "1 km"),
        stat("flow_words_100", "shape writer", "flow 100 words", 100, TypingStats.Stat.WORDS_FLOW),
        saved(1_000, "shortcut taker"),
        saved(10_000, "efficiency expert"),
        saved(100_000, "keystroke miser"),
        stat("t9_100", "old school", "type 100 words on the phone keypad", 100, TypingStats.Stat.WORDS_T9),
        stat("t9_1000", "keypad master", "type 1,000 words on the phone keypad", 1_000, TypingStats.Stat.WORDS_T9),
        stat("voice_100", "speak up", "dictate 100 words", 100, TypingStats.Stat.WORDS_VOICE),
        stat("voice_1000", "orator", "dictate 1,000 words", 1_000, TypingStats.Stat.WORDS_VOICE),
        streak(7, "one week"),
        streak(30, "one month"),
        streak(100, "hundred days"),
        Milestone("fixes_100", "safety net", "keep 100 corrections", 100) { it.total.correctionsKept },
        Milestone("fixes_1000", "spotless", "keep 1,000 corrections", 1_000) { it.total.correctionsKept },
        stat("shortcuts_25", "abbreviator", "expand 25 text shortcuts", 25, TypingStats.Stat.SHORTCUTS),
        stat("emoji_1", "first emoji", "send your first emoji", 1, TypingStats.Stat.EMOJI),
        stat("emoji_100", "emoji fan", "send 100 emoji", 100, TypingStats.Stat.EMOJI),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }
}

/** Numbers and distances as the stats page and the milestone banner write them. */
object StatsFormat {
    fun count(n: Long, locale: java.util.Locale = java.util.Locale.US): String = java.text.NumberFormat.getIntegerInstance(locale).format(n)

    /** metric, with a unit that keeps the number short: 8 mm, 4.2 cm, 12.5 m, 1.27 km */
    fun distance(um: Long, locale: java.util.Locale = java.util.Locale.US): String {
        val nf = java.text.NumberFormat.getNumberInstance(locale)
        fun fmt(v: Double, decimals: Int): String {
            nf.minimumFractionDigits = 0
            nf.maximumFractionDigits = decimals
            return nf.format(v)
        }
        val mm = um / 1_000.0
        return when {
            mm < 10 -> "${fmt(mm, 0)} mm"
            mm < 1_000 -> "${fmt(mm / 10, 1)} cm"
            mm < 1_000_000 -> "${fmt(mm / 1_000, if (mm < 100_000) 1 else 0)} m"
            else -> "${fmt(mm / 1_000_000, 2)} km"
        }
    }

    /** 45 s, 12 min, 3 h 20 min */
    fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "${s / 3600} h ${(s % 3600) / 60} min"
        }
    }
}
