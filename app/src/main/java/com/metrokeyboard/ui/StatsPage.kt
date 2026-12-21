package com.metrokeyboard.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.metrokeyboard.engine.Milestone
import com.metrokeyboard.engine.Milestones
import com.metrokeyboard.engine.StatsFormat
import com.metrokeyboard.engine.TypingStats
import com.metrokeyboard.engine.TypingStats.Stat
import com.metrokeyboard.ime.Prefs
import com.metrokeyboard.ime.StatsStore
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Typing statistics: big Metro numbers per section (words, keystrokes saved, Word Flow distance,
 * corrections, voice, speed), the last 30 days as bars, and the milestones with their progress.
 * Counts only; what each number means is written next to it.
 */
class StatsActivity : MetroPage() {
    override val pageTitle = "statistics"
    // the sections bring their own cards
    override val channelLeadCard = false
    private lateinit var body: LinearLayout
    /** where a section's rows go: [body], or in the channel look the section's card */
    private lateinit var into: LinearLayout
    private val locale: Locale get() = resources.configuration.locales[0]

    override fun buildPage() {
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(body)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun count(n: Long) = StatsFormat.count(n, locale)
    private fun date(epochDay: Long): String =
        LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)).lowercase(locale)

    private fun render() {
        body.removeAllViews()
        into = body
        val s = StatsStore.get(this)
        val t = s.total
        val today = s.day(s.today())

        if (!prefs.getBoolean(Prefs.STATS, true)) {
            line("statistics are off: turn on “keep typing statistics” in settings to count again.", 15f, Fonts.regular(this), top = 8, color = accentText)
                .apply { if (Skin.CHANNEL) inset() }
        }
        line(
            (if (s.since >= 0) "since ${date(s.since)} · " else "") + "today: ${count(today.words)} words, ${count(today.saved)} keystrokes saved",
            15f, Fonts.regular(this), top = 4, color = theme.subText,
        ).apply { if (Skin.CHANNEL) inset() }

        section("words", count(t.words), "finished words, each counted once, by the way it went in")
        row("typed letter by letter", t[Stat.WORDS_TAPPED])
        row("picked from suggestions", t[Stat.WORDS_SUGGESTED])
        row("word flow", t[Stat.WORDS_FLOW])
        row("t9", t[Stat.WORDS_T9])
        if (t[Stat.WORDS_VOICE] > 0) row("voice", t[Stat.WORDS_VOICE])
        row("text shortcuts", t[Stat.WORDS_SHORTCUT])
        row("characters typed", t[Stat.CHARS])

        section(
            "keystrokes saved", count(t.saved),
            "key presses a full keyboard would have needed, minus the ones you made: a suggestion saves the letters you didn't type, " +
                "a flowed word its length minus one, t9 the presses old multi-tap keypads needed, a shortcut its phrase minus the trigger",
        )
        row("suggestions", t[Stat.SAVED_SUGGESTION])
        row("word flow", t[Stat.SAVED_FLOW])
        row("t9", t[Stat.SAVED_T9])
        row("text shortcuts", t[Stat.SAVED_SHORTCUT])

        val um = t[Stat.FLOW_DISTANCE_UM]
        section("word flow", StatsFormat.distance(um, locale), "how far your finger travelled over the keys, measured with this screen's size")
        row("flowed words", t[Stat.WORDS_FLOW])
        if (t[Stat.WORDS_FLOW] > 0) row("per word", StatsFormat.distance(um / t[Stat.WORDS_FLOW], locale))

        section("corrections", count(t.correctionsKept), "corrections that stayed in the text")
        row("words corrected as you typed", t[Stat.AUTOCORRECTIONS])
        row("sentence fixes", t[Stat.SENTENCE_FIXES])
        row("undone with backspace", t[Stat.CORRECTIONS_UNDONE])

        if (t[Stat.WORDS_VOICE] > 0 || t[Stat.VOICE_MS] > 0) {
            section("voice", count(t[Stat.WORDS_VOICE]), "words dictated")
            row("listening time", StatsFormat.duration(t[Stat.VOICE_MS]))
        }

        val wpm = t.wpm
        section(
            "speed", if (wpm == null) "–" else "${count(Math.round(wpm))} wpm",
            "characters typed ÷ 5 per minute of active typing; a pause of more than 5 seconds between two key presses doesn't count as typing" +
                if (wpm == null) ". shown after a minute of typing." else "",
        )
        row("active typing time", StatsFormat.duration(t[Stat.ACTIVE_MS]))

        section("streak", "${s.currentStreak()} ${if (s.currentStreak() == 1) "day" else "days"}", "days in a row with at least one word")
        row("longest streak", "${s.bestStreak} ${if (s.bestStreak == 1) "day" else "days"}")
        row("emoji", t[Stat.EMOJI])
        row("pastes", t[Stat.PASTES])
        row("text shortcuts expanded", t[Stat.SHORTCUTS])

        header("last 30 days", body)
        val days = s.lastDays()
        into.addView(
            DayBars(this, days.map { it.second.words }.toLongArray(), theme.accent, theme.subText, date(days.first().first), "today", locale, theme),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (150 * dp).toInt()).apply { topMargin = (10 * dp).toInt() },
        )
        line("words per day", 13f, Fonts.regular(this), top = 4, color = theme.subText)

        val reachedCount = Milestones.all.count { s.reachedOn(it.id) != null }
        header("milestones", body)
        line("${reachedCount} of ${Milestones.all.size} reached", 15f, Fonts.regular(this), top = 4, color = theme.subText)
        for (m in Milestones.all) milestone(s, m)

        header("privacy", body)
        line(
            "only counts are kept, on this phone; never what you type. nothing is counted in password and private (incognito) fields.",
            15f, Fonts.regular(this), top = 8, color = theme.subText,
        )
        resetButton()
    }

    // ------------------------------------------------------------------ building blocks

    private fun line(s: String, sp: Float, tf: android.graphics.Typeface, top: Int = 0, color: Int = fg): TextView =
        text(s, sp, tf, top = top, color = color, parent = into)

    private fun header(s: String, parent: LinearLayout): TextView {
        if (Skin.CHANNEL) {
            // a caption and a card in the page body; the section's rows go into the card
            val (title, card) = ChannelUi.section(this, parent, theme, dp, s)
            into = card
            return title
        }
        return text(s, 32f, Fonts.light(this), top = 28, color = theme.accent, parent = parent)
    }

    /** a section: its name, the big number, what the number is */
    private fun section(name: String, big: String, meaning: String) {
        header(name, body)
        if (Skin.CHANNEL) line(big, 42f, Fonts.light(this), top = 6, color = accentText).apply { setSingleLine() }
        else line(big, 64f, Fonts.light(this), top = 2, color = theme.accent).apply { setSingleLine() }
        line(meaning, 13f, Fonts.regular(this), top = 4, color = theme.subText)
    }

    /** channel look: lines outside the cards line up with the captions */
    private fun TextView.inset() = setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)

    private fun row(label: String, value: Long) = row(label, count(value))

    private fun row(label: String, value: String) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.regular(this@StatsActivity)
            setTextColor(fg)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Fonts.semilight(this@StatsActivity)
            setTextColor(fg)
        })
        if (Skin.CHANNEL) {
            // a hairline over each row, the label and value a size smaller
            ChannelUi.divider(this, into, theme, dp)
            (r.getChildAt(0) as TextView).setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            (r.getChildAt(1) as TextView).setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            r.minimumHeight = (40 * dp).toInt()
        }
        into.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
    }

    private fun milestone(s: TypingStats, m: Milestone) {
        val on = s.reachedOn(m.id)
        line(m.title, if (Skin.CHANNEL) 17f else 22f, if (Skin.CHANNEL) Fonts.regular(this) else Fonts.semilight(this), top = 16,
            color = if (on != null) accentText else fg)
        line(m.description, if (Skin.CHANNEL) 14f else 15f, Fonts.regular(this), top = 2, color = theme.subText)
        into.addView(
            Meter(this, m.progress(s), theme.accent, theme.subText, theme),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ((if (Skin.CHANNEL) 12 else 6) * dp).toInt()).apply { topMargin = ((if (Skin.CHANNEL) 8 else 6) * dp).toInt() },
        )
        val status = if (on != null) "reached ${date(on)}" else "${value(m, minOf(m.value(s), m.target))} of ${value(m, m.target)}"
        line(status, 13f, Fonts.regular(this), top = 4, color = theme.subText)
    }

    private fun value(m: Milestone, v: Long): String = when (m.kind) {
        Milestone.Kind.COUNT -> count(v)
        Milestone.Kind.DISTANCE_UM -> StatsFormat.distance(v, locale)
        Milestone.Kind.DAYS -> "${count(v)} ${if (v == 1L) "day" else "days"}"
    }

    private fun resetButton() {
        val b = TextView(this).apply {
            text = "reset statistics"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Fonts.semibold(this@StatsActivity)
            setTextColor(fg)
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            background = android.graphics.drawable.GradientDrawable().apply { setStroke((2 * dp).toInt(), fg); setColor(0) }
            if (Skin.CHANNEL) ChannelUi.styleButton(this, theme, dp)
            setOnClickListener { confirmReset() }
        }
        into.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (16 * dp).toInt() })
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("reset statistics?")
            .setMessage("every count, the last 30 days, your streak and the milestones you reached are set back to zero. this can't be undone.")
            .setPositiveButton("reset") { _, _ ->
                StatsStore.reset(this)
                toast("statistics reset")
                render()
            }
            .setNegativeButton("cancel", null)
            .show()
    }
}

/**
 * A thin flat progress bar: the track in the secondary colour, the done part in the accent. In the
 * channel look a capsule: a framed, sunken silver track and a glossy accent fill ([theme] colours it).
 */
@SuppressLint("ViewConstructor")
class Meter(ctx: Context, private val fraction: Float, private val accent: Int, track: Int, private val theme: MetroTheme? = null) : View(ctx) {
    private val trackPaint = Paint().apply { color = (track and 0x00FFFFFF) or 0x55000000 }
    private val fill = Paint().apply { color = accent }
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    private fun drawChannel(c: Canvas) {
        val t = theme ?: MetroTheme.create(false, accent)
        val dp = resources.displayMetrics.density
        val h = height.toFloat()
        val r = h / 2
        box.set(0f, 0f, width.toFloat(), h)
        soft.shader = null
        soft.color = ChannelArt.frame(t)
        c.drawRoundRect(box, r, r, soft)
        box.inset(1f * dp, 1f * dp)
        soft.shader = LinearGradient(0f, box.top, 0f, box.bottom, ChannelArt.barBottom(t), ChannelArt.barTop(t), Shader.TileMode.CLAMP)
        c.drawRoundRect(box, r - dp, r - dp, soft)
        val f = fraction.coerceIn(0f, 1f)
        if (f <= 0f) return
        // at least a round cap's width, so a little progress still reads as a capsule
        box.right = box.left + maxOf(box.height(), box.width() * f)
        soft.shader = LinearGradient(0f, box.top, 0f, box.bottom,
            ChannelArt.mix(accent, 0xFFFFFFFF.toInt(), 0.35f), accent, Shader.TileMode.CLAMP)
        c.drawRoundRect(box, r - dp, r - dp, soft)
        soft.shader = null
    }

    override fun onDraw(c: Canvas) {
        if (Skin.CHANNEL) { drawChannel(c); return }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), trackPaint)
        c.drawRect(0f, 0f, width * fraction.coerceIn(0f, 1f), height.toFloat(), fill)
    }
}

/**
 * Words per day as flat accent bars, oldest left, today right; empty days are a hairline. The
 * largest day's number is written above the chart, the first and last day under it.
 */
@SuppressLint("ViewConstructor")
class DayBars(
    ctx: Context,
    private val values: LongArray,
    private val accent: Int,
    private val sub: Int,
    private val firstLabel: String,
    private val lastLabel: String,
    private val locale: Locale,
    /** the channel look's colours; with Skin.CHANNEL the bars are rounded capsules */
    private val theme: MetroTheme? = null,
) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val bar = Paint().apply { color = accent }
    private val faint = Paint().apply { color = (sub and 0x00FFFFFF) or 0x66000000 }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = sub
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        typeface = Fonts.regular(ctx)
    }

    init {
        val max = values.maxOrNull() ?: 0L
        contentDescription = "words per day, last ${values.size} days; most in a day: $max; today: ${values.lastOrNull() ?: 0}"
    }

    override fun onDraw(c: Canvas) {
        if (values.isEmpty()) return
        val max = values.max()
        val fm = label.fontMetrics
        val textH = fm.descent - fm.ascent
        val top = textH + 4 * dp
        val bottom = height - textH - 6 * dp
        // the scale: the busiest day
        label.textAlign = Paint.Align.LEFT
        c.drawText(if (max > 0) "${StatsFormat.count(max, locale)} words" else "no words yet", 0f, -fm.ascent, label)
        val n = values.size
        val gap = 2 * dp
        val w = (width - gap * (n - 1)) / n
        if (Skin.CHANNEL) {
            drawChannelBars(c, max, top, bottom, w, gap)
        } else for (i in 0 until n) {
            val x = i * (w + gap)
            val v = values[i]
            if (v <= 0 || max <= 0) {
                c.drawRect(x, bottom - 1 * dp, x + w, bottom, faint)
            } else {
                val h = maxOf(2 * dp, (bottom - top) * v / max)
                c.drawRect(x, bottom - h, x + w, bottom, bar)
            }
        }
        val y = height - fm.descent
        c.drawText(firstLabel, 0f, y, label)
        label.textAlign = Paint.Align.RIGHT
        c.drawText(lastLabel, width.toFloat(), y, label)
    }

    private val round = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    /** the channel bars: glossy accent capsules on a framed baseline groove, empty days as small dots */
    private fun drawChannelBars(c: Canvas, max: Long, top: Float, bottom: Float, w: Float, gap: Float) {
        val t = theme ?: MetroTheme.create(false, accent)
        val r = minOf(w / 2, 4 * dp)
        round.shader = null
        round.color = ChannelArt.withAlpha(ChannelArt.frame(t), 0xA0)
        box.set(0f, bottom - 1 * dp, width.toFloat(), bottom)
        c.drawRect(box, round)
        for (i in values.indices) {
            val x = i * (w + gap)
            val v = values[i]
            if (v <= 0 || max <= 0) {
                round.shader = null
                round.color = ChannelArt.frame(t)
                c.drawCircle(x + w / 2, bottom - 4 * dp, minOf(w / 2, 1.8f * dp), round)
            } else {
                val h = maxOf(2 * r, (bottom - 3 * dp - top) * v / max)
                box.set(x, bottom - 3 * dp - h, x + w, bottom - 3 * dp)
                round.shader = LinearGradient(box.left, 0f, box.right, 0f,
                    ChannelArt.mix(accent, 0xFFFFFFFF.toInt(), 0.30f), accent, Shader.TileMode.CLAMP)
                c.drawRoundRect(box, r, r, round)
            }
        }
        round.shader = null
    }
}
