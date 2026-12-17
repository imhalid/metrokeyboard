package com.metrokeyboard.engine.tinyfix

import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.Turkish.upperTr
import com.metrokeyboard.engine.tinyfix.rules.HeadSplit
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.DERIV_LOOKING_KEEP_APOS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.EVENT_HEADS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.GENERIC_ALONE_INST_HEADS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.GENERIC_INST_MODIFIERS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.GEO_HEADS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.HEAD_SUFFIX_RE
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.INSTITUTION_HEADS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.LANGUAGE_NAMES
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.MONTHS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.NON_APOSTROPHE_SUFFIX_RE
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.NON_INST_PREFIX
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.NO_APOS_PROPER_SUFFIX_RE
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.NO_APOS_RELIGION_OR_DERIVED
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.OFFICER_TITLE_HEADS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.OFFICER_TITLE_MODS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.OPTIONAL_APOS_ISM_IYET
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.PERSON_REL_BEFORE
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.PLURAL_PLACE_KEEP_APOS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.POST_HONORIFICS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.PRE_TITLES_ABBR
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.PRE_TITLES_FULL
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.PROPER_INFLECTIONAL_SUFFIX_RE
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.SAYIN_COMPOUND_FIRST
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.SAYIN_COMPOUND_TAIL
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.SAYIN_TITLES
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.STATE_HEADS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.TITLE_CONJUNCTIONS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.WEEKDAYS
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.capTr
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.fixNumberSuffix
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.foldTurkish
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.harmonizeAsciiSuffix
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.isInstitutionHead
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.isKinshipWord
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.isMediaTypeWord
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.isPhonologicallyValidProperSuffix
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.joinWithoutApostrophe
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.splitCalendarWord
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.splitHeadWord
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.splitHonorific
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.splitPostTitle

/** An unresolved ambiguous proper-name occurrence passed to an optional core or neural contextual disambiguator. */
class AmbigCandidateQuery(
    val start: Int,
    val end: Int,
    val base: String,
    val displayBase: String,
    val suffix: String,
    val hadApostrophe: Boolean,
    val atStart: Boolean,
    val isGiven: Boolean,
    val commonCand: String,
    val properCand: String,
    val leftRaw: String,
    val rightRaw: String,
)

/** Optional lexical/morphological resources supplied by the corrector for the full TDK proper-name rules. */
class SentenceResources(
    val known: KnownMisspellings? = null,
    val capitalShare: ((String) -> Double)? = null,
    val count: ((String) -> Double)? = null,
    val pair: ((String, String) -> Double)? = null,
    val isMorphWord: ((String) -> Boolean)? = null,
    /** Optional contextual disambiguator for ambiguous names (core linear model or pre-scored neural context). */
    val disambiguateAmbig: ((AmbigCandidateQuery) -> String?)? = null,
    /** Optional sink populated with every unresolved ambiguous name query. */
    val collectAmbig: MutableList<AmbigCandidateQuery>? = null,
)

class SentenceToken(
    val start: Int,
    val end: Int,
    val raw: String,
    var eff: String,
    var low: String,
    val isWord: Boolean,
    val isNumber: Boolean,
    /** Non-whitespace separator between previous token and this token. */
    val sepBefore: String,
    /** Exact raw substring between previous token and this token. */
    val gapBefore: String,
    /** Exact raw substring between this token and next token. */
    var gapAfter: String,
    val atStart: Boolean,
    var locked: Boolean,
)

/**
 * Port of tinyfix-tr src/sentence.ts: sentence punctuation, TDK proper-name capitalization, multi-word phrases,
 * titles, dates, missing spaces after full stops, apostrophe insertion/removal/relocation.
 * Statement order follows the TypeScript; the big applySentenceRules body is split into steps of [FullRules].
 */
object SentenceRules {
    val ABBREVIATIONS: Set<String> = linkedSetOf(
      "vb", "vs", "vd", "dr", "prof", "doç", "doc", "yrd", "öğr", "ogr", "gör", "gor", "av", "op", "uzm", "örn", "orn",
      "bkz", "bk", "krş", "krs", "yy", "no", "sn", "st", "tel", "cad", "sok", "mah", "apt", "s", "sf", "çev", "cev",
      "haz", "ed", "der", "alm", "ing", "fr", "lat", "ar", "far", "tic", "ltd", "şti", "sti", "aş", "as", "inc", "co",
      "mr", "mrs", "ms", "jr", "sr", "etc", "eg", "ie", "vol", "fig", "ca", "ör", "or", "mö", "bnb", "hz", "san",
      "bul", "blv", "km", "cm", "mm", "kg", "gr", "lt", "ml", "sa", "dk", "mhz", "ghz", "khz", "kb", "mb", "gb",
      "subsp", "sp", "spp", "var", "pav", "nr", "yyl", "ss", "pp", "tr", "ital", "bros",
      "müh", "muh", "mim", "ecz", "dt", "vet", "arb",
    )

    /** File extensions and top-level domains: "dosya.pdf", "site.com" are not two sentences. */
    val NOT_A_SENTENCE_START: Set<String> = linkedSetOf(
      "com", "net", "org", "edu", "gov", "mil", "int", "io", "ai", "dev", "app", "tr", "uk", "us", "info", "biz", "xyz",
      "html", "htm", "js", "mjs", "ts", "tsx", "jsx", "css", "scss", "json", "md", "txt", "pdf", "doc", "docx", "xls",
      "xlsx", "ppt", "pptx", "odt", "rtf", "png", "jpg", "jpeg", "gif", "svg", "webp", "ico", "mp3", "mp4", "wav", "mov",
      "avi", "mkv", "zip", "rar", "gz", "tar", "exe", "dmg", "apk", "py", "java", "kt", "swift", "rs", "go", "rb", "php",
      "sh", "sql", "xml", "csv", "yml", "yaml", "toml", "lock", "log", "env", "ini", "cfg",
    )

    /** Suffixes accepted in minimal (no-resources) fallback mode for unit tests. */
    private val FALLBACK_NAME_SUFFIXES: Set<String> = LinkedHashSet(
        (
            "a e ya ye ı i u ü yı yi yu yü da de ta te dan den tan ten ın in un ün nın nin nun nün yın yin yun yün " +
                "la le yla yle lı li lu lü ca ce ça çe cı ci cu cü daki deki taki teki dakı dır dir dur dür tır tir tur tür " +
                "sı si su sü sın sin sun sün sına sine " +
                "nda nde ndan nden na ne nı ni nu nü yken iken ydı ydi ydu ydü"
            ).split(" "),
    )

    private val NO_APOSTROPHE_NAME = Js.re("(?:ca|ce|ça|çe|lı|li|lu|lü|cı|ci|cu|cü|çı|çi|çu|çü)$")
    private val LETTER = Js.re("\\p{L}")
    private val LOWER = Js.re("^[a-zçğıöşüâîûäëïóúñ]")
    private val ROMAN = Js.re("^[IVXLCDM]+$")
    private val WORD_CHAR = Js.re("[\\p{L}\\p{N}'’]")

    /** Verbal-noun predicate words following lowercase "alman" ("alman gerek", "alman daha iyi olur"). */
    private val ALMAN_VERBAL_NEXT: Set<String> = linkedSetOf(
      "gerek", "gerekiyor", "gerekir", "gerekecek", "gerekti", "gerekirdi", "lazım", "şart",
      "zorunlu", "mümkün", "daha", "iyi", "doğru", "yanlış", "saçma", "mantıklı", "için",
      "halde", "durumunda", "mı", "mi", "bile", "da", "de", "olur", "olacak", "önemli",
    )

    /** Religious/social context words near "alevi" that disambiguate it from "alev + i" ("its flame"). */
    private val ALEVI_SECT_CTX: Set<String> = linkedSetOf(
      "sünni", "şii", "bektaşi", "aile", "aileler", "köy", "köyü", "köyde", "mahalle", "inanç",
      "inancı", "kültür", "kültürü", "toplum", "toplumu", "vatandaş", "cemevi", "cem", "dede",
      "mezhep", "mezhebi", "gelenek", "geleneği", "halk", "türkmen", "islam", "müslüman",
    )

    /** Words that indicate a human possessor right after an ambiguous name's genitive ("Bahar'ın annesi", "Kaya'nın masasına"). */
    private val HUMAN_POSSESSED_NEXT: Set<String> = linkedSetOf(
      "annesi", "annesini", "annesine", "annesinde", "annesinden", "annesinin", "annesiyle",
      "babası", "babasını", "babasına", "babasında", "babasından", "babasının", "babasıyla",
      "ablası", "ablasını", "ablasına", "abisi", "abisini", "abisine", "ağabeyi",
      "kardeşi", "kardeşini", "kardeşine", "kardeşiyle", "eşi", "karısı", "kocası", "oğlu", "kızı",
      "evi", "evini", "evine", "evinde", "evinden", "evinin",
      "ofisi", "ofisini", "ofisine", "ofisinde", "ofisinden",
      "masası", "masasını", "masasına", "masasında", "masasından",
      "arabası", "arabasını", "arabasına", "arabasında", "arabasıyla",
      "telefonu", "telefonunu", "numarası", "numarasını", "düğünü", "düğününe", "düğününü",
      "doğum", "ödevi", "ödevini", "sınav", "sonucu", "şarkıları", "şarkılarını", "romanları",
      "romanlarını", "şiirleri", "şiirlerini", "kitabı", "kitabını", "eserleri", "eserlerini",
      "bisikleti", "bisikletini", "çantası", "çantasını", "defteri", "defterini",
      "kalemi", "gözlüğü", "bilgisayarı", "işi", "işini", "yeni",
    )

    /** Single-word famous literary titles that take capitalization + apostrophe after an author's genitive ("Tanpınar'ın Huzur'unu okumak"). */
    private val SINGLE_WORD_WORKS: Set<String> = linkedSetOf(
      "huzur", "yaban", "eylül", "çalıkuşu", "tutunamayanlar", "sefiller", "dava", "şato",
      "dönüşüm", "veba", "körlük", "simyacı", "satranç", "yabancı", "kumarbaz", "budala",
      "ecinniler", "diriliş", "obligomov", "oblomov", "goriot", "emma", "dracula", "frankenstein",
    )

    /** Single-word famous Turkish newspapers/magazines before "dergisi/gazetesi" ("Varlık dergisine"). */
    private val SINGLE_WORD_PUBLICATIONS: Set<String> = linkedSetOf(
      "varlık", "cumhuriyet", "hürriyet", "milliyet", "sabah", "sözcü", "posta", "zaman",
      "birgün", "evrensel", "karar", "akşam", "güneş", "takvim", "yeniçağ", "aydınlık",
      "notos", "hece", "dergâh", "dergah", "kafa", "bavul", "ot", "uykusuz", "penguen",
      "leman", "atlas", "papirüs", "hisar", "yön", "kadro", "markopaşa", "akbaba", "millî",
    )

    /** Verbs/nouns proving a literary work context after "<Author>'ın <Work>". */
    private val READING_CTX_RE = Js.re("^(?:oku|bitir|yaz|incele|beğen|sev|anlat|kitap|roman|eser|yayım|basıl|çevir|bırak|başla)")

    /** Common words that should NEVER be capitalized as surnames after a first name when followed by a typical compound/verb. */
    private val COMMON_OBJECT_AFTER_SURNAME_VERBS: Set<String> = linkedSetOf(
      "yaktı", "yakıyor", "yakmış", "yaksın", "attı", "atıyor", "atmış", "topladı", "topluyor",
      "aldı", "alıyor", "gördü", "görüyor", "yedi", "yiyor", "içti", "içiyor", "açtı", "açıyor",
      "taktı", "takıyor", "giydi", "giyiyor", "sürdü", "sürüyor", "kırdı", "kırıyor", "kesti", "kesiyor",
      "döktü", "döküyor", "çizdi", "çiziyor", "yazdı", "yazıyor", "okudu", "okuyor", "söyledi", "söylüyor",
      "verdi", "veriyor", "tuttu", "tutuyor", "buldu", "buluyor", "dikti", "dikiyor",
    )

    /** Common Turkish words that collide with surnames as nouns/adjectives/verbs and need extra care after a first name. */
    private val VERY_COMMON_SURNAME_COLLISIONS: Set<String> = linkedSetOf(
      "ak", "al", "ay", "can", "er", "gün", "kan", "kır", "ok", "su", "bal", "baş", "dağ", "dal",
      "gök", "gül", "taş", "tok", "ulu", "boz", "sarı", "kara", "uzun", "kısa", "büyük", "küçük",
      "genç", "yeni", "eski", "iyi", "güzel", "doğru", "açık", "kapalı", "sert", "kuru", "özel",
      "temel", "uyar", "uçar", "gezer", "sever", "okur", "keser", "yazar", "bakar", "tutar",
      "gider", "gelir", "bilir", "kalır", "alır", "verir", "eder", "olur", "döner", "düşer",
      "ateş", "çiçek", "güneş", "bulut", "deniz", "toprak", "yıldız", "kaya", "demir", "çelik",
      "altın", "gümüş", "bakır", "tunç", "ipek", "şeker", "ekşi", "tatlı", "kuzu", "kurt",
      "aslan", "kaplan", "kartal", "şahin", "doğan", "ceylan", "tavşan", "koç", "kılıç",
      "kalkan", "bayrak", "sancak", "uçak", "kalem", "kitap", "duman", "rüzgar", "yağmur",
      "bahar", "eylül", "nisan", "mayıs", "ocak", "bayram", "barış", "savaş", "zafer", "umut",
      "sevgi", "özlem", "mutlu", "güven", "erdem", "onur", "ufuk", "huzur", "varlık", "öykü",
      "masal", "rüya", "hayal", "neşe", "sevinç", "kader", "melek", "nur", "pınar", "ırmak",
      "nehir", "dere", "göl", "orman", "çınar", "meşe", "lale", "menekşe", "kiraz", "elmas",
      "inci", "mercan", "yakut", "sedef", "zengin", "fakir", "yalnız", "çalışkan", "sağlam",
      "parlak", "keskin", "önder", "öner", "sayın", "seçkin", "bilgin", "kahraman", "usta",
      "terzi", "çoban", "avcı", "balcı", "bağcı", "yazıcı", "yapıcı", "topçu", "dalgıç",
      "kalaycı", "ekinci", "sütçü", "tütüncü", "çiftçi", "köse", "topal", "koca", "kocaman",
      "torun", "kardeş", "arkadaş", "komşu", "misafir", "yoldaş", "yurt", "yayla", "kural",
      "metin", "saygın", "coşkun", "ergin", "yetkin", "sezer", "güler", "tekin", "şen", "tan",
      "oral", "arslan", "yılmaz", "korkmaz", "durmaz", "sönmez", "dönmez", "ölmez", "solmaz",
      "söylemez", "yüksel", "uyan", "uyanık", "uslu", "yaman", "yanık", "yeşil", "kızıl", "mavi",
      "üstün", "ünlü", "uğurlu", "varol", "vural", "yaşar", "yavuz", "yurtsever", "başar",
      "gündüz", "gürbüz", "kaymak", "pala", "tarhan", "tosun", "yörük", "dursun", "poyraz",
    )

    /** Common Turkish adjectives/months/nouns in SEED_GIVEN that must NOT trigger alone after relationship words ("kızım mutlu oldu"). */
    private val COMMON_GIVEN_ADJECTIVES: Set<String> = linkedSetOf(
      "mutlu", "zeki", "emin", "adil", "aziz", "galip", "halis", "kamil", "kudret", "mahir",
      "metin", "nadir", "nezih", "önder", "sadık", "saygın", "seçkin", "servet", "şeref", "şerif",
      "taşkın", "temel", "ulvi", "yaman", "yücel", "yüksel", "arzu", "duygu", "eylem", "gaye",
      "gizem", "gözde", "imge", "kıymet", "pembe", "seher", "şirin", "yaprak", "yeter", "adalet",
      "bayram", "cuma", "eylül", "nisan", "kasım", "ramazan", "devrim", "savaş", "zafer", "sultan",
      "barış", "umut", "sevgi", "özlem", "güven", "inanç", "huzur", "neşe", "sevinç", "hayal",
      "rüya", "masal", "öykü", "doğa", "ışık", "güneş", "bulut", "yağmur", "toprak", "çiçek",
      "gül", "bahar", "deniz", "can", "kaya", "demir", "çelik", "ateş", "yıldız", "kader",
      "nur", "ipek", "evren", "pınar", "gönül", "aslı", "cihan", "saadet", "defne", "doruk",
    )
    /** JS `text[i]`: one UTF-16 unit as a string, or null (undefined) out of range. */
    internal fun at(text: String, i: Int): String? = if (i >= 0 && i < text.length) text.substring(i, i + 1) else null

    /** JS `text[i] ?? ""`. */
    internal fun atOr(text: String, i: Int): String = at(text, i) ?: ""

    internal fun capitalize(word: String): String = if (word.isEmpty()) word else upperTr(word.substring(0, 1)) + word.substring(1)

    private fun wordStart(text: String, end: Int): Int {
        var start = end
        while (start > 0 && WORD_CHAR.containsMatchIn(text.substring(start - 1, start))) start--
        return start
    }

    internal fun continuesAsAddress(text: String, end: Int): Boolean {
        val next = at(text, end) ?: return false
        if ("@/\\:_=#&?%".contains(next) && next != "?") return true
        if (next == "?" && LETTER.containsMatchIn(atOr(text, end + 1))) return true
        return (next == "." || next == "-") && WORD_CHAR.containsMatchIn(atOr(text, end + 1))
    }

    internal fun precededByAddress(text: String, start: Int): Boolean {
        val prev = at(text, start - 1)
        return prev != null && "@/\\:_.#".contains(prev)
    }

    private val DOUBLE_DOT = Js.re("\\.\\.")
    private val HAS_N = Js.re("\\p{N}")
    private val HAS_LU = Js.re("\\p{Lu}")
    private val STARTS_LU = Js.re("^\\p{Lu}")
    private val OPENER = Js.re("[\\s\"'“‘«(\\[]")

    private fun endsSentence(text: String, punctStart: Int, punctEnd: Int): Boolean {
        val run = text.substring(punctStart, punctEnd)
        if (run.contains("…") || DOUBLE_DOT.containsMatchIn(run)) return false
        val before = at(text, punctStart - 1)
        if (before == null || !WORD_CHAR.containsMatchIn(before)) return false
        val start = wordStart(text, punctStart)
        val word = text.substring(start, punctStart)
        if (HAS_N.containsMatchIn(word)) return false
        if (word.length == 1) return false
        if (ROMAN.containsMatchIn(word) || HAS_LU.containsMatchIn(word.substring(1))) return false
        if (lowerTr(word) in ABBREVIATIONS) return false
        if (precededByAddress(text, start)) return false
        if (!run.contains(".") || run.startsWith("!") || run.startsWith("?")) {
            val capitalized = STARTS_LU.containsMatchIn(word)
            if (capitalized && !isSentenceStartAt(text, start)) return false
        }
        return true
    }

    private fun isSentenceStartAt(text: String, start: Int): Boolean {
        var index = start - 1
        while (index >= 0 && OPENER.containsMatchIn(text.substring(index, index + 1))) index--
        return index < 0 || ".!?…".contains(text[index])
    }

    /**
     * Whether a dot/exclamation/question glued between two letter runs (`left[punct]right`) is a real missing-space
     * sentence boundary (not a domain, file name, abbreviation, camelCase or address).
     */
    fun isMissingSpaceBoundary(
        text: String,
        leftStart: Int,
        left: String,
        @Suppress("UNUSED_PARAMETER") punctAt: Int,
        rightStart: Int,
        right: String,
        isWordOrFixable: (String) -> Boolean,
    ): Boolean {
        val rightEnd = rightStart + right.length
        if (WORD_CHAR.containsMatchIn(atOr(text, leftStart - 1)) || precededByAddress(text, leftStart)) return false
        if (WORD_CHAR.containsMatchIn(atOr(text, rightEnd)) || continuesAsAddress(text, rightEnd)) return false
        if (HAS_LU.containsMatchIn(left.substring(1)) || HAS_LU.containsMatchIn(right.substring(1))) return false
        val leftLower = lowerTr(left)
        val rightLower = lowerTr(right)
        if (leftLower in ABBREVIATIONS || rightLower in NOT_A_SENTENCE_START) return false
        if (!isWordOrFixable(leftLower) || !isWordOrFixable(rightLower)) return false
        return true
    }

    private val MISSING_SPACE = Js.re("(\\p{L}{2,})([.!?])(\\p{L}{2,})")

    private fun covering(result: List<Correction>, start: Int, end: Int): Int = result.indexOfFirst { it.start < end && it.end > start }

    private val BY_START: Comparator<Correction> = compareBy { it.start }

    internal fun sortByStart(result: MutableList<Correction>) = result.sortWith(BY_START)

    /**
     * Adds missing spaces, TDK proper-name capitals, multi-word phrases, titles, dates, apostrophe fixes and
     * sentence-start capitals to [corrections] (sorted, non-overlapping).
     */
    fun applySentenceRules(
        text: String,
        corrections: List<Correction>,
        isWord: (String) -> Boolean,
        nameFor: (String, Boolean) -> String? = { _, _ -> null },
        stemsOf: (String) -> List<String>? = { null },
        resources: SentenceResources? = null,
    ): List<Correction> {
        val result = ArrayList(corrections)
        val spaced = LinkedHashSet<Int>()

        // 1. Missing space after a sentence end between two real words: "merhaba.ben" -> "merhaba. Ben".
        for (match in MISSING_SPACE.findAll(text)) {
            val leftStart = match.range.first
            val left = match.groupValues[1]
            val punctAt = leftStart + left.length
            val rightStart = punctAt + 1
            val right = match.groupValues[3]
            val rightEnd = rightStart + right.length
            if (WORD_CHAR.containsMatchIn(atOr(text, leftStart - 1)) || precededByAddress(text, leftStart)) continue
            if (WORD_CHAR.containsMatchIn(atOr(text, rightEnd)) || continuesAsAddress(text, rightEnd)) continue
            if (HAS_LU.containsMatchIn(left.substring(1)) || HAS_LU.containsMatchIn(right.substring(1))) continue
            if (covering(result, punctAt, punctAt + 1) != -1) continue
            val wordFix = covering(result, rightStart, rightEnd)
            val leftFix = covering(result, leftStart, punctAt)
            fun asFixed(index: Int, fallback: String): String {
                val fix = if (index == -1) null else result[index]
                return if (fix != null && !fix.replacement.contains(" ")) fix.replacement else fallback
            }
            val leftLower = lowerTr(asFixed(leftFix, left))
            val rightLower = lowerTr(asFixed(wordFix, right))
            if (leftLower in ABBREVIATIONS || rightLower in NOT_A_SENTENCE_START) continue
            if (!isWord(leftLower) || !isWord(rightLower)) continue
            val punct = text.substring(punctAt, punctAt + 1)
            spaced.add(punctAt)
            if (wordFix == -1) {
                result.add(
                    Correction(punctAt, rightEnd, text.substring(punctAt, rightEnd), "$punct ${capitalize(right)}", CandidateKind.PUNCT, 6.0),
                )
            } else {
                val existing = result[wordFix]
                if (existing.start != rightStart) continue
                result[wordFix] = existing.copy(
                    start = punctAt,
                    original = text.substring(punctAt, existing.end),
                    replacement = "$punct ${capitalize(existing.replacement)}",
                )
            }
        }
        sortByStart(result)

        // Minimal fallback path when called directly from unit tests without `resources`.
        if (resources == null || resources.known?.hasProperData != true) {
            applyMinimalRules(text, result, spaced, isWord, nameFor, stemsOf)
            applySentenceStartCapitals(text, result, spaced)
            sortByStart(result)
            return result
        }

        FullRules(text, result, spaced, isWord, stemsOf, resources, resources.known).run()
        return result
    }

    private class NameRes(val display: String, val suffix: String, val hadApos: Boolean, val isCommon: Boolean = false)

    private val TOKEN_RE = Js.re("\\p{L}+(?:['’]\\p{L}+)*|\\d+")
    private val DIGITS = Js.re("^\\d+$")
    private val NUM_OR_UNDERSCORE = Js.re("[\\p{N}_]")
    private val SPACE_ONLY = Js.re("^[ \\t]+$")
    private val DOT_SPACE = Js.re("^\\.[ \\t]+$")
    // JS /[çğıöşüâîû]/i (no u flag): case-insensitive via toUpperCase, so the capitals match too but "ı" stays only "ı"
    // (its upper case "I" is ASCII) and "İ" does not match.
    private val TURKISH_MARKS_CI = Js.re("[çÇğĞıöÖşŞüÜâÂîÎûÛ]")
    private val TURKISH_MARKS = Js.re("[çğıöşüâîû]")
    private val WORK_CUE = Js.re("^(?:oku|bitir|yaz|izle|seyret|roman|kitap|film|dizi|oyun|eser|tiyatro|yazar|yönetmen|tablo|resim|sahne|başyapıt|çevir|baskı|yayım|sinema|şair|ödül|etkilen|beğen|duygulan|bırak|anlat|albüm|şarkı)")
    private val SPECIAL_DAY_CUE = Js.re("^(?:tören|kutlu|kutla|anma|etkinlik|program|konuşma|resmî|resmi|millî|milli|bayram|tebrik|mesaj|hafta|hediye|armağan|yürüyüş|saygı|minnet|mart|mayıs|haziran|şubat|kasım)")
    private val VOWEL_FINAL = Js.re("[aeıioöuüâîû]$")
    private val POSS_NOUN_END = Js.re("(?:s[ıiuü]|l[ae]r[ıi])(?:n[ıiuü]n|nd[ae]n?|n[aeıiuü]|yl[ae])?$")
    private val AUTHOR_GEN = Js.re("'(?:ın|in|un|ün|nın|nin|nun|nün)$")
    private val FOUR_DIGITS = Js.re("^\\d{4}$")
    private val NUMBER_SUFFIX = Js.re("(\\d+(?:[.:]\\d+)?)(')?([a-zçğıöşü]+)(?![\\p{L}\\p{N}_])")
    private val LETTER_OR_UNDERSCORE = Js.re("[\\p{L}_]")
    private val READING_OR_WATCHING = Js.re("^(?:oku|bitir|yaz|izle|seyret|roman|kitap|film|dizi|oyun|eser|tiyatro)")
    private val BARE_INSTITUTION_OFFICES: Set<String> = linkedSetOf(
        "başbakanlık", "bakanlık", "müdürlük", "başkanlık", "rektörlük", "dekanlık", "valilik", "kaymakamlık",
    )
    private val LOWER_WORD = Js.re("^[a-zçğıöşü]+$")
    private val CONS_S_END = Js.re("[bcdfghjklmnpqrtvwxz]s$")
    private val LAR_PLUS = Js.re("^l[ae]r.+")
    private val CCS_START = Js.re("^[cçs]")
    private val LIK_END = Js.re("l[ıiuü]k$")
    private val LI_CI_END = Js.re("(?:l[ıiuü]|[cç][ıiuü])$")
    private val LAR_END = Js.re("l[ae]r$")
    private val KI_OR_COP = Js.re("^(?:ki(?:l[ae]r(?:[aeıiuü]|[dt][ae]n?|[ıiuü]n)?)?|ki(?:n[aeıiuü]|nd[ae]n?|n[ıiuü]n)?|yd[ıiuü][mk]?|ym[ıiuü]ş|n|m)$")
    private val POSS_RELOC = Js.re("(?:m[ıiuü]z|n[ıiuü]z)$")
    private val DA_END = Js.re("[dt][ae]$")
    private val DENIZ_CUE = Js.re("^(?:gir|yüz|atla|dökül|açıl|bak|in)")
    private val GUL_CUE = Js.re("^(?:bahçe|su|reçel|yaprak|diken|koku)")
    private val UNAMBIG_MIXED_INST_HEADS: Set<String> = linkedSetOf(
        "üniversitesi", "bakanlığı", "valiliği", "kaymakamlığı", "lisesi", "hastanesi", "belediyesi", "pastanesi", "bakkaliyesi",
    )
    private val STRICT_APPOSITIVE_HEADS: Set<String> = linkedSetOf("şirketi", "kulübü", "grubu", "holdingi")
    private val NATIONALITY_GENERIC_MOD: Set<String> = linkedSetOf(
        "alman", "fransız", "ingiliz", "amerikan", "italyan", "ispanyol", "rus", "yunan", "japon",
        "çin", "türk", "osmanlı", "sovyet", "avrupa", "asya", "afrika", "arap", "ermeni", "yahudi",
        "kürt", "rum", "bulgar", "sırp", "macar", "hollanda", "belçika", "isveç", "norveç", "polonya",
    )
    private val GENERIC_NAT_INST_HEADS: Set<String> = linkedSetOf(
        "kulübü", "başkanlığı", "idaresi", "müdürlüğü", "bölümü", "kütüphanesi", "müzesi",
        "mahkemesi", "komitesi", "konseyi", "partisi", "birliği", "federasyonu", "derneği",
        "vakfı", "şirketi", "tiyatrosu", "operası", "hastanesi", "okulu", "fakültesi",
        "merkezi", "dairesi", "şubesi", "ofisi", "yurdu", "elçiliği",
    )
    private val OFFICER_ROLE_FOLLOW_BLOCK: Set<String> = linkedSetOf(
        "olan", "olarak", "oldu", "olmuş", "olacak", "idi", "seçildi", "atandı", "görev", "görevini",
    )
    private val GEO_MODIFIERS: Set<String> = linkedSetOf(
        "antik", "millî", "milli", "tabiat", "büyük", "küçük", "yeni", "eski", "kızıl", "kara", "ak", "beyaz",
        "yeşil", "mavi", "sarı", "orta", "iç", "doğu", "batı", "kuzey", "güney", "kuzeydoğu", "kuzeybatı",
        "güneydoğu", "güneybatı", "yukarı", "aşağı", "birinci", "ikinci", "üçüncü", "meydan", "deniz", "barış",
        "ateşkes", "şehitler", "şehitleri", "sultan", "gazi", "paşa", "mustafa", "kemal", "atatürk", "selçuklu",
        "anadolu", "uluslararası", "devlet",
    )
    private val STRICT_KNOWN_GEO_HEADS: Set<String> = linkedSetOf(
        "kanalı", "sokağı", "savaşı", "dağları", "mahallesi", "hanı", "koyu", "kemeri", "feneri",
        "istasyonu", "otogarı", "stadı", "arenası", "plajı", "tepesi", "vadisi", "kenti", "hamamı",
        "çarşısı", "çeşmesi", "kilisesi", "otoyolu", "geçidi", "limanı", "iskelesi",
    )
    private val COPULA_DIR = Js.re("^[dt][ıiuü]r$")

    private fun stripCircumflex(s: String): String =
        s.replace("â", "a").replace("î", "i").replace("û", "u").replace("Â", "A").replace("Î", "I").replace("Û", "U")

    /** The full TDK proper-name & apostrophe engine (resources.known present); one instance per call. */
    private class FullRules(
        val text: String,
        val result: MutableList<Correction>,
        val spaced: Set<Int>,
        val isWord: (String) -> Boolean,
        val stemsOf: (String) -> List<String>?,
        val resources: SentenceResources,
        val known: KnownMisspellings,
    ) {
        val isMorphWord: (String) -> Boolean = resources.isMorphWord ?: isWord
        val capShare: (String) -> Double = resources.capitalShare ?: { 0.0 }
        val lexCount: (String) -> Double = resources.count ?: { 0.0 }
        val lexPair: (String, String) -> Double = resources.pair ?: { _, _ -> 0.0 }
        val tokens = ArrayList<SentenceToken>()
        var textHasTurkishMarks = false
        var sentenceHasAsciiFixes = false

        fun covering(start: Int, end: Int): Int = result.indexOfFirst { it.start < end && it.end > start }

        fun tokAt(i: Int): SentenceToken? = tokens.getOrNull(i)

        fun run() {
            buildTokens()
            textHasTurkishMarks = TURKISH_MARKS_CI.containsMatchIn(text)
            sentenceHasAsciiFixes = result.any { r ->
                val o = lowerTr(r.original)
                val rep = lowerTr(r.replacement)
                o != rep && foldTurkish(o) == foldTurkish(rep)
            }
            step2Phrases()
            step3Dates()
            step3bNumbers()
            step4WrongApostrophes()
            step5Conjunctions()
            step6aInstitutions()
            step6aOfficers()
            step6bGeo()
            step7aAbbrevTitles()
            step7bFullTitles()
            step7cSayin()
            step7dHonorifics()
            step7eKinship()
            step7fRelations()
            step7gMedia()
            step7hPersonChains()
            step8SingleWords()
            step9()
        }

        /** Token list of words & numbers (skipping address/code-glued tokens) with post-core effective forms. */
        fun buildTokens() {
            for (m in TOKEN_RE.findAll(text)) {
                val start = m.range.first
                val raw = m.value
                val end = start + raw.length
                val isNum = DIGITS.containsMatchIn(raw)
                if (!isNum) {
                    if (precededByAddress(text, start)) continue
                    if (continuesAsAddress(text, end) && end !in spaced) continue
                    if (NUM_OR_UNDERSCORE.containsMatchIn(atOr(text, end)) || NUM_OR_UNDERSCORE.containsMatchIn(atOr(text, start - 1))) continue
                }
                var eff = raw
                var lockedByCore = false
                val covIdx = covering(start, end)
                if (covIdx != -1) {
                    val fix = result[covIdx]
                    if (fix.start == start && fix.end == end && !fix.replacement.contains(" ")) {
                        eff = fix.replacement
                    } else if (fix.start in spaced && fix.end == end && fix.replacement.contains(" ")) {
                        eff = fix.replacement.substring(fix.replacement.indexOf(' ') + 1)
                    } else {
                        lockedByCore = true
                    }
                }
                val prevTok = tokens.lastOrNull()
                val gapBefore = if (prevTok != null) text.substring(prevTok.end, start) else text.substring(0, start)
                if (prevTok != null) prevTok.gapAfter = gapBefore
                val sepBefore = Js.trim(gapBefore)
                val atStart = isSentenceStartAt(text, start) ||
                    (prevTok != null && prevTok.end in spaced && gapBefore.length == 1)
                tokens.add(
                    SentenceToken(
                        start, end, raw, eff, lowerTr(eff), !isNum, isNum, sepBefore, gapBefore, text.substring(end),
                        atStart, lockedByCore,
                    ),
                )
            }
        }

        /** Sets a token's effective replacement, merging with any existing core/missing-space fix. */
        fun setToken(tok: SentenceToken, nextText: String, lock: Boolean = false) {
            if (lock) tok.locked = true
            if (nextText == tok.eff || nextText.replace("'", "’") == tok.eff) return
            tok.eff = nextText
            tok.low = lowerTr(nextText)
            val idx = covering(tok.start, tok.end)
            if (idx == -1) {
                if (nextText != tok.raw) {
                    result.add(Correction(tok.start, tok.end, tok.raw, nextText, CandidateKind.PUNCT, 6.0))
                    sortByStart(result)
                }
                return
            }
            val existing = result[idx]
            if (existing.start == tok.start && existing.end == tok.end) {
                if (nextText == tok.raw) result.removeAt(idx) else result[idx] = existing.copy(replacement = nextText)
                return
            }
            if (existing.start in spaced && existing.end == tok.end) {
                val spIdx = existing.replacement.indexOf(' ')
                if (spIdx != -1) {
                    result[idx] = existing.copy(replacement = existing.replacement.substring(0, spIdx + 1) + nextText)
                }
            }
        }

        /** Adjacent tokens separated only by spaces/tabs. */
        @Suppress("UNUSED_PARAMETER")
        fun adjSpace(a: SentenceToken, b: SentenceToken): Boolean = SPACE_ONLY.containsMatchIn(b.gapBefore)

        /** `a` followed by "." + spaces and then `b` ("Prof. Dr. Ahmet"). */
        @Suppress("UNUSED_PARAMETER")
        fun adjDotSpace(a: SentenceToken, b: SentenceToken): Boolean = DOT_SPACE.containsMatchIn(b.gapBefore)

        fun isCap(tok: SentenceToken): Boolean = STARTS_LU.containsMatchIn(tok.eff)

        fun isAllCaps(tok: SentenceToken): Boolean =
            tok.eff.length >= 2 && tok.eff == upperTr(tok.eff) && tok.eff != lowerTr(tok.eff)

        fun isMixedInnerCap(tok: SentenceToken): Boolean = !isAllCaps(tok) && HAS_LU.containsMatchIn(tok.eff.substring(1))

        /** A proper name entry, exact or unique ASCII-folded (when safe). */
        fun lookupName(stemLow: String, allowAscii: Boolean): NameEntry? {
            val exact = known.nameEntry(stemLow)
            if (exact != null) return exact
            if (allowAscii && !TURKISH_MARKS.containsMatchIn(stemLow) && !isMorphWord(stemLow)) {
                return known.asciiNameEntry(stemLow)
            }
            return null
        }

        /** True when a lowercase form is strictly a common word (has a morphological stem other than `base`). */
        fun isCommonWordCollision(wholeLow: String, baseLow: String): Boolean {
            val stems = stemsOf(wholeLow)
            if (stems == null || stems.isEmpty()) return isWord(wholeLow)
            return stems.any { s -> s != baseLow && s != lowerTr(baseLow) }
        }

        /** `tok` as a person's first name (Turkish given name or ambiguous given name; never languages/places). */
        fun resolveGivenName(tok: SentenceToken): NameRes? {
            if (!tok.isWord || isAllCaps(tok) || isMixedInnerCap(tok)) return null
            val low = tok.low
            fun lookupPersonFirst(s: String): String? {
                val g = known.givenNameFor(s)
                if (!g.isNullOrEmpty()) return g
                val ne = known.nameEntry(s)
                if (ne != null && !ne.noApos && s !in LANGUAGE_NAMES && s !in NO_APOS_RELIGION_OR_DERIVED) {
                    return known.givenNameFor(s)
                }
                return null
            }
            val apos = low.indexOf('\'')
            if (apos > 0) {
                val stem = low.substring(0, apos)
                val suf = low.substring(apos + 1)
                val disp = lookupPersonFirst(stem) ?: (if (known.nameEntry(stem)?.noApos == true) null else known.nameFor(stem))
                if (!disp.isNullOrEmpty() && PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf)) return NameRes(disp, suf, true)
                return null
            }
            val bare = known.givenNameFor(low)
            if (!bare.isNullOrEmpty()) return NameRes(bare, "", false)
            for (cut in low.length - 1 downTo 3) {
                val base = low.substring(0, cut)
                val suf = low.substring(cut)
                val disp = known.givenNameFor(base)
                if (disp.isNullOrEmpty()) continue
                if (isCommonWordCollision(low, base)) continue
                if (isMorphWord(low) && known.nameEntry(base) == null && lexCount("$base'$suf") < maxOf(5.0, lexCount(low) * 2)) continue
                if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(lowerTr(disp), suf)) {
                    return NameRes(disp, suf, false)
                }
                if (sentenceHasAsciiFixes || !textHasTurkishMarks) {
                    val harm = harmonizeAsciiSuffix(lowerTr(disp), suf)
                    if (harm != null) return NameRes(disp, harm, false)
                }
            }
            if ((sentenceHasAsciiFixes || !textHasTurkishMarks) && !TURKISH_MARKS.containsMatchIn(low)) {
                val asc = known.asciiNameEntry(low)
                if (asc != null && !asc.noApos && !known.givenNameFor(lowerTr(asc.name)).isNullOrEmpty()) {
                    return NameRes(asc.name, "", false)
                }
            }
            return null
        }

        /** `tok` as a person's surname (bare or suffixed). */
        fun resolveSurname(tok: SentenceToken, allowCommon: Boolean): NameRes? {
            if (!tok.isWord || isAllCaps(tok) || isMixedInnerCap(tok)) return null
            val low = tok.low
            val apos = low.indexOf('\'')
            if (apos > 0) {
                val stem = low.substring(0, apos)
                val suf = low.substring(apos + 1)
                val disp = known.surnameFor(stem)
                if (!disp.isNullOrEmpty() && PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf)) {
                    return NameRes(disp, suf, true, stem in VERY_COMMON_SURNAME_COLLISIONS)
                }
                if (allowCommon && isCap(tok) && !tok.atStart && PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf)) {
                    return NameRes(tok.eff.substring(0, apos), suf, true, false)
                }
                return null
            }
            val dispBare = known.surnameFor(low)
            if (!dispBare.isNullOrEmpty()) {
                val isCom = low in VERY_COMMON_SURNAME_COLLISIONS
                if (!isCom || allowCommon) return NameRes(dispBare, "", false, isCom)
            }
            val alreadyCapMid = isCap(tok) && !tok.atStart
            if (alreadyCapMid) return null
            for (cut in low.length - 1 downTo 2) {
                val base = low.substring(0, cut)
                val suf = low.substring(cut)
                val disp = known.surnameFor(base)
                if (disp.isNullOrEmpty()) continue
                if (isCommonWordCollision(low, base)) continue
                val isCom = base in VERY_COMMON_SURNAME_COLLISIONS
                if (isCom && !allowCommon) continue
                if (isMorphWord(low) && known.nameEntry(base) == null && capShare(low) < 0.35 && lexCount(low) >= 20) continue
                if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(lowerTr(disp), suf)) {
                    return NameRes(disp, suf, false, isCom)
                }
                if (sentenceHasAsciiFixes || !textHasTurkishMarks) {
                    val harm = harmonizeAsciiSuffix(lowerTr(disp), suf)
                    if (harm != null) return NameRes(disp, harm, false, isCom)
                }
            }
            return null
        }

        /** Left/right raw context around `tokIdx` reflecting all already-applied sentence/core fixes. */
        fun buildContextAround(tokIdx: Int): Pair<String, String> {
            val target = tokens[tokIdx]
            val leftFrom = maxOf(0, target.start - 140)
            val rightTo = minOf(text.length, target.end + 100)
            val leftRaw = StringBuilder()
            var cur = leftFrom
            for (k in 0 until tokIdx) {
                val t = tokens[k]
                if (t.end <= leftFrom) continue
                if (t.start >= target.start) break
                if (t.start < cur) continue
                val disp = if (t.atStart && t.isWord && LOWER.containsMatchIn(t.eff)) capitalize(t.eff) else t.eff
                leftRaw.append(text, cur, t.start).append(disp)
                cur = t.end
            }
            leftRaw.append(text, cur, target.start)
            val rightRaw = StringBuilder()
            cur = target.end
            for (k in tokIdx + 1 until tokens.size) {
                val t = tokens[k]
                if (t.end <= target.end) continue
                if (t.start >= rightTo) break
                if (t.start < cur) continue
                val disp = if (t.atStart && t.isWord && LOWER.containsMatchIn(t.eff)) capitalize(t.eff) else t.eff
                rightRaw.append(text, cur, t.start).append(disp)
                cur = t.end
            }
            // JS text.slice(cur, rightTo): empty when cur > rightTo.
            if (cur < rightTo) rightRaw.append(text, cur, rightTo)
            return Pair(leftRaw.toString(), rightRaw.toString())
        }

        fun formatProper(displayBase: String, suffix: String, takesApos: Boolean): String {
            if (suffix.isEmpty()) return displayBase
            return if (takesApos) "$displayBase'$suffix" else "$displayBase$suffix"
        }

        // STEP 2: Multi-word canonical & mined proper phrases (PHRASE_APOS / PHRASE_NOAPOS).
        fun step2Phrases() {
            val hasWorkSentenceCue = tokens.any { t -> t.isWord && WORK_CUE.containsMatchIn(t.low) }
            val hasSpecialDaySentenceCue = tokens.withIndex().any { (idx, t) ->
                (t.isWord && SPECIAL_DAY_CUE.containsMatchIn(t.low)) ||
                    (t.isNumber && idx + 1 < tokens.size && tokens[idx + 1].isWord && tokens[idx + 1].low.split("'")[0] in MONTHS)
            }
            var i = 0
            while (i < tokens.size) {
                val tok = tokens[i]
                if (!tok.isWord || tok.locked) { i++; continue }
                val candidates = known.phrasesStartingWith(tok.low, true)
                if (candidates.isEmpty()) { i++; continue }
                for (phrase in candidates) {
                    val len = phrase.words.size
                    if (i + len > tokens.size) continue
                    var ok = true
                    for (k in 1 until len) {
                        if (!adjSpace(tokens[i + k - 1], tokens[i + k])) { ok = false; break }
                    }
                    if (!ok) continue
                    for (k in 0 until len - 1) {
                        val tw = tokens[i + k].low
                        val pw = phrase.words[k]
                        if (tw != pw && foldTurkish(tw) != foldTurkish(pw)) { ok = false; break }
                    }
                    if (!ok) continue

                    val lastTok = tokens[i + len - 1]
                    val lastPw = phrase.words[len - 1]
                    val lastDisp = phrase.displayWords[len - 1]
                    val lastLow = lastTok.low
                    val apos = lastLow.indexOf('\'')
                    var matchedSuffix: String? = null

                    if (lastLow == lastPw || foldTurkish(lastLow) == foldTurkish(lastPw)) {
                        matchedSuffix = ""
                    } else if (apos > 0) {
                        val stem = lastLow.substring(0, apos)
                        val suf = lastLow.substring(apos + 1)
                        if ((stem == lastPw || foldTurkish(stem) == foldTurkish(lastPw)) &&
                            (HEAD_SUFFIX_RE.containsMatchIn(suf) || PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf))
                        ) {
                            matchedSuffix = suf
                        }
                    } else {
                        val rawLow = lowerTr(lastTok.raw)
                        for (form in if (rawLow != lastLow) listOf(lastLow, rawLow) else listOf(lastLow)) {
                            if (form.startsWith(lastPw) && form.length > lastPw.length) {
                                val suf = form.substring(lastPw.length)
                                val p3sg = VOWEL_FINAL.containsMatchIn(lastPw) &&
                                    (lastPw in INSTITUTION_HEADS || lastPw in GEO_HEADS || lastPw in STATE_HEADS || lastPw in EVENT_HEADS)
                                if ((PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) || HEAD_SUFFIX_RE.containsMatchIn(suf)) &&
                                    isPhonologicallyValidProperSuffix(lastPw, suf, p3sgHead = p3sg)
                                ) {
                                    matchedSuffix = suf
                                    break
                                }
                                val harm = harmonizeAsciiSuffix(lastPw, suf, p3sgHead = p3sg)
                                if (harm != null) {
                                    matchedSuffix = harm
                                    break
                                }
                            } else {
                                val fForm = foldTurkish(form)
                                val fPw = foldTurkish(lastPw)
                                if (fForm.startsWith(fPw) && fForm.length > fPw.length) {
                                    // JS form.slice(lastPw.length): "" past the end.
                                    val suf = if (lastPw.length <= form.length) form.substring(lastPw.length) else ""
                                    val p3sg = VOWEL_FINAL.containsMatchIn(lastPw) &&
                                        (lastPw in INSTITUTION_HEADS || lastPw in GEO_HEADS || lastPw in STATE_HEADS || lastPw in EVENT_HEADS)
                                    if ((PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) || HEAD_SUFFIX_RE.containsMatchIn(suf)) &&
                                        isPhonologicallyValidProperSuffix(lastPw, suf, p3sgHead = p3sg)
                                    ) {
                                        matchedSuffix = suf
                                        break
                                    }
                                    val harm = harmonizeAsciiSuffix(lastPw, suf, p3sgHead = p3sg)
                                    if (harm != null) {
                                        matchedSuffix = harm
                                        break
                                    }
                                }
                            }
                        }
                    }

                    if (matchedSuffix == null && apos > 0) {
                        val joined = lastLow.replace("'", "")
                        if (joined.startsWith(lastPw) && joined.length > lastPw.length) {
                            val suf = joined.substring(lastPw.length)
                            if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(lastPw, suf)) {
                                matchedSuffix = suf
                            }
                        }
                    }

                    if (matchedSuffix == null) continue

                    if (phrase.context == "era") {
                        var anyCap = false
                        for (k in 0 until len) {
                            val ct = tokens[i + k]
                            if (isCap(ct) && (!ct.atStart || k > 0)) anyCap = true
                        }
                        if (!anyCap && matchedSuffix == "") {
                            val afterEra = if (i + len < tokens.size && adjSpace(lastTok, tokens[i + len])) tokens[i + len] else null
                            val modifiesPossNoun = afterEra != null && !isCap(afterEra) && POSS_NOUN_END.containsMatchIn(afterEra.low)
                            if (modifiesPossNoun) continue
                        }
                    } else if (phrase.context == "day") {
                        if (matchedSuffix == "" && !hasSpecialDaySentenceCue) continue
                    } else if (phrase.context == "work") {
                        val prevAuthorGen = i > 0 &&
                            adjSpace(tokens[i - 1], tok) &&
                            isCap(tokens[i - 1]) &&
                            AUTHOR_GEN.containsMatchIn(tokens[i - 1].low)
                        var allContentCap = true
                        for (k in 0 until len) {
                            val ct = tokens[i + k]
                            if (ct.low !in TITLE_CONJUNCTIONS && !isCap(ct)) { allContentCap = false; break }
                        }
                        if (!hasWorkSentenceCue && !prevAuthorGen && !allContentCap) continue
                    }

                    for (k in 0 until len - 1) {
                        val curTok = tokens[i + k]
                        val targetDisp = phrase.displayWords[k]
                        if (isCap(curTok) && stripCircumflex(curTok.eff) == stripCircumflex(targetDisp)) {
                            curTok.locked = true
                        } else {
                            setToken(curTok, targetDisp, true)
                        }
                    }
                    setToken(lastTok, formatProper(lastDisp, matchedSuffix, phrase.takesApos), true)
                    i += len - 1
                    break
                }
                i++
            }
        }

        // STEP 3: Specific dates ("12 haziran 2027 cumartesi", "17 aralıka").
        fun step3Dates() {
            for (i in 0 until tokens.size - 1) {
                val dayTok = tokens[i]
                val monthTok = tokens[i + 1]
                if (!dayTok.isNumber || !monthTok.isWord || monthTok.locked) continue
                if (!adjSpace(dayTok, monthTok)) continue
                val dayNum = Js.number(dayTok.raw)
                if (dayNum < 1 || dayNum > 31) continue
                if (dayTok.sepBefore == "." || dayTok.gapBefore.endsWith(".") || dayTok.gapBefore.endsWith(",")) continue

                val mSplit = splitCalendarWord(monthTok.low, MONTHS) ?: continue
                setToken(monthTok, formatProper(capTr(mSplit.stem), mSplit.suffix, true), true)

                var nextIdx = i + 2
                if (nextIdx < tokens.size &&
                    tokens[nextIdx].isNumber &&
                    adjSpace(tokens[nextIdx - 1], tokens[nextIdx]) &&
                    FOUR_DIGITS.containsMatchIn(tokens[nextIdx].raw)
                ) {
                    nextIdx++
                }
                if (nextIdx < tokens.size && tokens[nextIdx].isWord && adjSpace(tokens[nextIdx - 1], tokens[nextIdx])) {
                    val wTok = tokens[nextIdx]
                    val wSplit = splitCalendarWord(wTok.low, WEEKDAYS)
                    if (wSplit != null) {
                        setToken(wTok, formatProper(capTr(wSplit.stem), wSplit.suffix, true), true)
                    }
                }
            }
        }

        // STEP 3b: Numbers + Turkish inflectional/ordinal suffixes ("1985te" -> "1985'te", "2nci" -> "2'nci").
        fun step3bNumbers() {
            for (m in NUMBER_SUFFIX.findAll(text)) {
                val start = m.range.first
                val full = m.value
                val end = start + full.length
                val numPart = m.groupValues[1]
                val hadApos = m.groups[2] != null
                val rawSuf = m.groupValues[3]
                if (precededByAddress(text, start) || LETTER_OR_UNDERSCORE.containsMatchIn(atOr(text, start - 1))) continue
                if (continuesAsAddress(text, end) && end !in spaced) continue
                if (covering(start, end) != -1) continue
                val lastInt = if (numPart.contains(".")) numPart.substring(numPart.lastIndexOf('.') + 1)
                else if (numPart.contains(":")) numPart.substring(numPart.lastIndexOf(':') + 1)
                else numPart
                val fixedSuf = fixNumberSuffix(lastInt, rawSuf, hadApos)
                if (fixedSuf.isNullOrEmpty()) continue
                val rep = "$numPart'$fixedSuf"
                if (rep != full) {
                    result.add(Correction(start, end, full, rep, CandidateKind.PUNCT, 6.0))
                }
            }
            sortByStart(result)
        }

        // STEP 4: Wrong-apostrophe removal & relocation (TDK kesme_yanlis W1–W6).
        fun step4WrongApostrophes() {
            val hasReadingOrWatchingCtx = tokens.any { t -> t.isWord && READING_OR_WATCHING.containsMatchIn(t.low) }
            for (i in tokens.indices) {
                val tok = tokens[i]
                if (!tok.isWord || tok.locked) continue
                if (!tok.eff.contains("'") && !tok.eff.contains("’")) continue
                if (tok.gapBefore.endsWith("-")) continue

                val norm = tok.eff.replace("’", "'")
                val parts = norm.split("'")
                if (parts.any { it.isEmpty() }) continue

                // W1: multiple apostrophes.
                if (parts.size >= 3) {
                    val stem = parts[0]
                    val rest1 = parts[1]
                    val restAll = parts.subList(1, parts.size).joinToString("")
                    val lowStem = lowerTr(stem)
                    val lowRest1 = lowerTr(rest1)
                    val isTurkishSuffixMid = stem.length >= 3 &&
                        LOWER_WORD.containsMatchIn(rest1) &&
                        (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(lowRest1) || NON_APOSTROPHE_SUFFIX_RE.containsMatchIn(lowRest1))
                    if (!isTurkishSuffixMid) continue
                    if (NON_APOSTROPHE_SUFFIX_RE.containsMatchIn(lowRest1) || lowStem in LANGUAGE_NAMES || lowStem in NO_APOS_RELIGION_OR_DERIVED) {
                        val stemPlus1 = joinWithoutApostrophe(stem, rest1, isMorphWord)
                        val finalJoined = if (parts.size == 3) joinWithoutApostrophe(stemPlus1, parts[2], isMorphWord)
                        else stemPlus1 + parts.subList(2, parts.size).joinToString("")
                        setToken(tok, finalJoined, true)
                    } else {
                        setToken(tok, "$stem'$restAll", true)
                    }
                    continue
                }

                val stem = parts[0]
                val suffix = parts[1]
                val lowStem = lowerTr(stem)
                val lowSuffix = lowerTr(suffix)
                val prevTok = if (i > 0 && adjSpace(tokens[i - 1], tok)) tokens[i - 1] else null

                if (stem.length >= 2 && stem == upperTr(stem) && stem != lowerTr(stem)) continue
                if (stem.length < 3 || STARTS_LU.containsMatchIn(suffix)) continue

                // W2: derivational or plural suffix right after the apostrophe.
                if (NON_APOSTROPHE_SUFFIX_RE.containsMatchIn(lowSuffix)) {
                    val joined = joinWithoutApostrophe(stem, suffix, isMorphWord)
                    val lowJoined = lowerTr(joined)
                    val stemEntry = known.nameEntry(lowStem)
                    val properDisp = stemEntry?.name ?: if (isCap(tok)) stem else null
                    val unseenJoined = !isMorphWord(lowJoined) && lexCount(lowJoined) == 0.0
                    val isForeignPluralBrandBlock = unseenJoined &&
                        ((lowSuffix.startsWith("l") && CONS_S_END.containsMatchIn(lowStem)) ||
                            (LAR_PLUS.containsMatchIn(lowSuffix) &&
                                known.givenNameFor(lowStem).isNullOrEmpty() &&
                                known.surnameFor(lowStem).isNullOrEmpty() &&
                                capShare(lowStem) < 0.6))
                    if (!isForeignPluralBrandBlock &&
                        !properDisp.isNullOrEmpty() &&
                        (isMorphWord(lowJoined) || lexCount(lowJoined) >= 1 || lowSuffix.startsWith("l") || CCS_START.containsMatchIn(lowSuffix))
                    ) {
                        setToken(tok, joinWithoutApostrophe(properDisp, suffix, isMorphWord), true)
                        continue
                    }
                }

                // W3a: language name before the apostrophe.
                if (lowStem in LANGUAGE_NAMES) {
                    setToken(tok, capTr(lowStem) + suffix, true)
                    continue
                }

                // W3b-opt: -izm/-iyet religions keep their apostrophe.
                if (lowStem in OPTIONAL_APOS_ISM_IYET) {
                    if (!isCap(tok)) setToken(tok, "${capTr(lowStem)}'$suffix", true) else tok.locked = true
                    continue
                }

                // W3b: derived religion/ideology/demonym.
                if (lowStem in NO_APOS_RELIGION_OR_DERIVED) {
                    setToken(tok, joinWithoutApostrophe(capTr(lowStem), suffix, isMorphWord), true)
                    continue
                }
                val existingProperStem = known.nameEntry(lowStem)
                if (lowStem !in DERIV_LOOKING_KEEP_APOS && (existingProperStem == null || existingProperStem.noApos)) {
                    val aposCount = lexCount(lowStem + "'" + lowSuffix)
                    val softPlain = joinWithoutApostrophe(if (isCap(tok)) stem else capTr(lowStem), suffix, isMorphWord)
                    val lowSoftPlain = lowerTr(softPlain)
                    val joinCount = maxOf(lexCount(lowStem + lowSuffix), lexCount(lowSoftPlain))
                    if (LIK_END.containsMatchIn(lowStem) && lowStem.length >= 6 && aposCount <= joinCount) {
                        val root = lowStem.substring(0, lowStem.length - 3)
                        if ((known.nameEntry(root) != null || !known.ambigNameFor(root).isNullOrEmpty()) && isMorphWord(lowSoftPlain)) {
                            setToken(tok, softPlain, true)
                            continue
                        }
                    }
                    if (LI_CI_END.containsMatchIn(lowStem) && lowStem.length >= 6 && aposCount * 3 <= joinCount) {
                        val root = lowStem.substring(0, lowStem.length - 2)
                        if ((known.nameEntry(root) != null || !known.ambigNameFor(root).isNullOrEmpty()) && isMorphWord(lowSoftPlain)) {
                            setToken(tok, softPlain, true)
                            continue
                        }
                    }
                }

                // W3c: plural proper noun before the apostrophe.
                if (LAR_END.containsMatchIn(lowStem) && lowStem.length >= 6 && lowStem !in PLURAL_PLACE_KEEP_APOS) {
                    val singular = lowStem.substring(0, lowStem.length - 3)
                    if (known.nameEntry(singular) != null ||
                        !known.givenNameFor(singular).isNullOrEmpty() ||
                        !known.surnameFor(singular).isNullOrEmpty() ||
                        !known.ambigNameFor(singular).isNullOrEmpty() ||
                        singular == "alman" ||
                        singular in NO_APOS_RELIGION_OR_DERIVED ||
                        (singular.length >= 5 && LI_CI_END.containsMatchIn(singular) && known.nameEntry(singular.substring(0, singular.length - 2)) != null)
                    ) {
                        setToken(tok, (if (isCap(tok)) stem else capTr(lowStem)) + suffix, true)
                        continue
                    }
                }

                // W4: institution head before the apostrophe.
                if (isInstitutionHead(lowStem, prevTok?.low)) {
                    val workProneHead = lowStem == "müzesi" || lowStem == "oteli" || lowStem == "derneği" ||
                        lowStem == "enstitüsü" || lowStem == "çiftliği" || lowStem == "kulübü" || lowStem == "tiyatrosu"
                    if (workProneHead && hasReadingOrWatchingCtx) continue
                    if (isCap(tok)) {
                        setToken(tok, joinWithoutApostrophe(stem, suffix, isMorphWord), true)
                    } else {
                        setToken(tok, joinWithoutApostrophe(stem, suffix, isMorphWord), false)
                    }
                    continue
                }
                if (isCap(tok) && lowStem in BARE_INSTITUTION_OFFICES) {
                    setToken(tok, joinWithoutApostrophe(stem, suffix, isMorphWord), true)
                    continue
                }

                // W5: misplaced apostrophe inside a proper name's suffix chain.
                if (known.nameEntry(lowStem) == null &&
                    known.givenNameFor(lowStem).isNullOrEmpty() &&
                    known.surnameFor(lowStem).isNullOrEmpty() &&
                    known.ambigNameFor(lowStem).isNullOrEmpty()
                ) {
                    val isKiOrCop = KI_OR_COP.containsMatchIn(lowSuffix)
                    val isPossReloc = POSS_RELOC.containsMatchIn(lowStem) || (!isMorphWord(lowStem) && DA_END.containsMatchIn(lowStem))
                    if (isKiOrCop || isPossReloc) {
                        val joinedLow = lowStem + lowSuffix
                        for (cut in lowStem.length - 1 downTo 3) {
                            val base = joinedLow.substring(0, cut)
                            val combinedSuf = joinedLow.substring(cut)
                            val ne = known.nameEntry(base)
                            if (ne?.noApos == true) continue
                            val disp = if (isKiOrCop) (ne?.name ?: known.givenNameFor(base) ?: known.surnameFor(base)) else ne?.name
                            if (disp.isNullOrEmpty()) continue
                            if (NON_APOSTROPHE_SUFFIX_RE.containsMatchIn(combinedSuf)) continue
                            if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(combinedSuf) &&
                                isPhonologicallyValidProperSuffix(lowerTr(disp), combinedSuf)
                            ) {
                                setToken(tok, "$disp'$combinedSuf", true)
                                break
                            }
                        }
                        if (tok.locked) continue
                    }
                }

                // W6: common noun with a wrong apostrophe.
                val lowJoined = lowStem + lowSuffix
                val softenedJoined = joinWithoutApostrophe(stem, suffix, isMorphWord)
                val lowSoftJoined = lowerTr(softenedJoined)
                val morphValidJoined = isMorphWord(lowJoined) || isMorphWord(lowSoftJoined)
                val effJoinedCount = maxOf(lexCount(lowJoined), lexCount(lowSoftJoined))
                if (!isCap(tok)) {
                    val nameEnt = lookupName(lowStem, sentenceHasAsciiFixes)
                    if (nameEnt != null) {
                        val fixedSuf = harmonizeAsciiSuffix(lowerTr(nameEnt.name), lowSuffix) ?: suffix
                        setToken(tok, formatProper(nameEnt.name, fixedSuf, !nameEnt.noApos), true)
                        continue
                    }
                    val personDisp = known.givenNameFor(lowStem) ?: known.surnameFor(lowStem)
                    if (!personDisp.isNullOrEmpty() && !morphValidJoined) {
                        setToken(tok, "$personDisp'$suffix", true)
                        continue
                    }
                    if (lowStem in POST_HONORIFICS &&
                        prevTok != null &&
                        (known.givenNameFor(prevTok.low) != null || known.nameEntry(prevTok.low) != null || (isCap(prevTok) && !prevTok.atStart))
                    ) {
                        continue
                    }
                    val lowAposCount = lexCount(lowStem + "'" + lowSuffix)
                    if (known.ambigNameFor(lowStem).isNullOrEmpty() &&
                        morphValidJoined &&
                        (lowAposCount == 0.0 || lowAposCount * 3 < effJoinedCount)
                    ) {
                        setToken(tok, softenedJoined, true)
                        continue
                    }
                    if (!known.ambigNameFor(lowStem).isNullOrEmpty() && morphValidJoined) {
                        val nextTok = if (i + 1 < tokens.size) tokens[i + 1] else null
                        val commonCue = (lowStem == "deniz" && nextTok != null && DENIZ_CUE.containsMatchIn(nextTok.low)) ||
                            (lowStem == "gül" && nextTok != null && GUL_CUE.containsMatchIn(nextTok.low))
                        if (commonCue) {
                            setToken(tok, softenedJoined, true)
                            continue
                        }
                    }
                } else if (tok.atStart) {
                    val startAposCount = lexCount(lowStem + "'" + lowSuffix)
                    if (known.nameEntry(lowStem) == null &&
                        known.ambigNameFor(lowStem).isNullOrEmpty() &&
                        known.givenNameFor(lowStem).isNullOrEmpty() &&
                        known.surnameFor(lowStem).isNullOrEmpty() &&
                        lowStem !in MONTHS &&
                        lowStem !in WEEKDAYS &&
                        capShare(lowStem) < 0.55 &&
                        morphValidJoined &&
                        effJoinedCount >= 10 &&
                        startAposCount <= 25 &&
                        startAposCount * 8 < effJoinedCount
                    ) {
                        setToken(tok, softenedJoined, true)
                        continue
                    }
                }
            }
        }

        // STEP 5: capitalized internal conjunctions inside capitalized titles ("Radyo Ve Televizyon").
        fun step5Conjunctions() {
            for (i in 1 until tokens.size - 1) {
                val tok = tokens[i]
                if (!tok.isWord || tok.locked || tok.atStart) continue
                if (tok.eff != "Ve" && tok.eff != "İle") continue
                val prev = tokens[i - 1]
                val next = tokens[i + 1]
                if (!prev.isWord || !next.isWord || !adjSpace(prev, tok) || !adjSpace(tok, next)) continue
                if (isCap(prev) && !isAllCaps(prev) && isCap(next) && !isAllCaps(next)) {
                    setToken(tok, lowerTr(tok.eff), true)
                }
            }
        }

        // STEP 6a: compositional institutions ("Boğaziçi üniversitesinde", "Yıldız pastanesinden").
        fun step6aInstitutions() {
            for (i in 1 until tokens.size) {
                val tok = tokens[i]
                if (!tok.isWord || tok.locked) continue
                if (isCap(tok)) continue
                val hSplit = splitHeadWord(tok.low, INSTITUTION_HEADS) ?: continue
                val prev = tokens[i - 1]
                if (!prev.isWord || !adjSpace(prev, tok)) continue
                if (!isInstitutionHead(hSplit.head, prev.low)) continue

                if (prev.low.contains("'") || prev.raw.contains("'") || prev.raw.contains("’")) continue
                if (!splitHeadWord(prev.low, INSTITUTION_HEADS)?.suffix.isNullOrEmpty()) continue
                if (hSplit.head == "odası" && (prev.low == "köy" || prev.low == "mahalle" || prev.low == "semt" || prev.low == "otel")) continue
                var startIdx = i
                var hasProperAnchor = false
                var j = i - 1
                while (j >= maxOf(0, i - 6)) {
                    val cur = tokens[j]
                    val right = tokens[j + 1]
                    if (!cur.isWord || !adjSpace(cur, right) || cur.low.contains("'") || cur.raw.contains("'") || cur.raw.contains("’")) break
                    if (!splitHeadWord(cur.low, INSTITUTION_HEADS)?.suffix.isNullOrEmpty()) break
                    val lw = cur.low
                    if ((lw == "ve" || lw == "ile") && j > 0 && tokens[j - 1].isWord && adjSpace(tokens[j - 1], cur)) {
                        startIdx = j
                        j--
                        continue
                    }
                    val neCur = known.nameEntry(lw)
                    val isNameToken = (neCur != null && !neCur.noApos) ||
                        known.acronymFor(lw) != null ||
                        (isCap(cur) && !cur.atStart && lw !in NON_INST_PREFIX) ||
                        (isCap(cur) && cur.atStart && ((neCur != null && !neCur.noApos) || lw in GENERIC_INST_MODIFIERS || capShare(lw) >= 0.45))
                    val isInstMod = lw in GENERIC_INST_MODIFIERS || lw in INSTITUTION_HEADS
                    val h = hSplit.head
                    val isAmbigShopName = j == i - 1 &&
                        known.ambigNameFor(lw) != null &&
                        (h == "pastanesi" || h == "bakkaliyesi" || h == "lokantası" || h == "restoranı" || h == "oteli" || h == "kafesi" ||
                            h == "fırını" || h == "eczanesi" || h == "kitabevi" || h == "yayınevi" || h == "lisesi" || h == "koleji" ||
                            h == "hastanesi" || h == "üniversitesi" || h == "bankası")
                    if (isNameToken && lw !in NON_INST_PREFIX && lw !in GENERIC_INST_MODIFIERS) {
                        hasProperAnchor = true
                        startIdx = j
                        j--
                        continue
                    }
                    if (isAmbigShopName) {
                        hasProperAnchor = true
                        startIdx = j
                        j--
                        continue
                    }
                    if (lw in INSTITUTION_HEADS && (cur.locked || isCap(cur))) {
                        hasProperAnchor = true
                        startIdx = j
                        break
                    }
                    if (isInstMod) {
                        if (isCap(cur) && !cur.atStart && lw !in NON_INST_PREFIX) hasProperAnchor = true
                        if (lw == "dokuz" || lw == "ondokuz" || lw == "marmara" || lw == "boğaziçi" || lw == "uludağ" || lw == "osmangazi" ||
                            lw == "hacettepe" || lw == "gazi" || lw == "ege" || lw == "anadolu" || lw == "ziraat" || lw == "içişleri" ||
                            lw == "dışişleri" || lw == "bankacılık" || lw == "sosyal" || lw == "bakanlar" || lw == "meteoroloji" ||
                            lw == "radyo" || lw == "diyanet"
                        ) {
                            hasProperAnchor = true
                        }
                        startIdx = j
                        j--
                        continue
                    }
                    break
                }
                while (startIdx < i && (tokens[startIdx].low == "ve" || tokens[startIdx].low == "ile")) startIdx++
                if (startIdx >= i || !hasProperAnchor) continue
                if (startIdx > 0 && tokens[startIdx - 1].low == "bir") continue
                if (tokens[startIdx].gapBefore.endsWith("-")) continue

                var hasAlreadyCapPrefix = false
                for (jj in startIdx until i) {
                    val cur = tokens[jj]
                    if (STARTS_LU.containsMatchIn(cur.raw) && (!cur.atStart || jj > startIdx || isAllCaps(cur) || known.nameEntry(cur.low) != null)) {
                        hasAlreadyCapPrefix = true
                        break
                    }
                }
                if (hasAlreadyCapPrefix) {
                    val safeTwoWordOfficial = startIdx == i - 1 &&
                        !isAllCaps(prev) &&
                        known.nameEntry(prev.low) != null &&
                        !known.nameEntry(prev.low)!!.noApos &&
                        hSplit.head in UNAMBIG_MIXED_INST_HEADS
                    if (!safeTwoWordOfficial) continue
                }
                if (startIdx == i - 1 && hSplit.head in GENERIC_ALONE_INST_HEADS && tokens[startIdx].low in NON_INST_PREFIX) continue
                if (hSplit.head in STRICT_APPOSITIVE_HEADS) {
                    val pl = prev.low
                    val hasInstMod = pl == "spor" || pl == "jimnastik" || pl == "anonim" || pl == "limited" || pl == "ticaret" ||
                        pl == "yatırım" || pl == "inşaat" || pl == "sanayi" || pl == "gençlik" || pl == "kültür" ||
                        pl == "denizcilik" || pl == "havacılık"
                    if (!hasInstMod) continue
                }
                if (hSplit.head == "bölümü") {
                    var hasUnivAnchor = false
                    for (jj in startIdx until i) {
                        val l = tokens[jj].low
                        if (l == "üniversitesi" || l == "fakültesi" || l == "edebiyatı") {
                            hasUnivAnchor = true
                            break
                        }
                    }
                    if (!hasUnivAnchor) continue
                }
                if (startIdx == i - 1 && tokens[startIdx].low in NATIONALITY_GENERIC_MOD && hSplit.head in GENERIC_NAT_INST_HEADS) continue
                val h = hSplit.head
                if (startIdx == i - 1 &&
                    (h == "belediyesi" || h == "hastanesi" || h == "mahkemesi" || h == "okulu" || h == "müzesi" || h == "kütüphanesi") &&
                    known.nameEntry(prev.low) == null &&
                    known.ambigNameFor(prev.low).isNullOrEmpty() &&
                    prev.low !in GENERIC_INST_MODIFIERS
                ) {
                    continue
                }
                if (h == "fakültesi" && tokens[startIdx].low == "bilimler") continue

                for (jj in startIdx until i) {
                    val cur = tokens[jj]
                    if (cur.locked) continue
                    if (cur.low == "ve" || cur.low == "ile") {
                        setToken(cur, cur.low, true)
                    } else {
                        val ne = lookupName(cur.low, sentenceHasAsciiFixes)
                        val acro = known.acronymFor(cur.low)
                        setToken(cur, acro ?: ne?.name ?: capTr(cur.eff), true)
                    }
                }
                setToken(tok, capTr(hSplit.head) + hSplit.suffix, true)
            }
        }

        // STEP 6a-officer: institution officer titles ("Türk Dil Kurumu Başkanı'na").
        fun step6aOfficers() {
            var i = 1
            while (i < tokens.size) {
                val prev = tokens[i - 1]
                val tok = tokens[i]
                if (!prev.isWord || !tok.isWord || tok.locked || !adjSpace(prev, tok)) { i++; continue }
                val prevIsBareInst = (prev.locked || isCap(prev)) &&
                    (prev.low in INSTITUTION_HEADS || prev.low in STATE_HEADS || prev.low == "belediye" || prev.low == "meclis")
                if (!prevIsBareInst) { i++; continue }

                val titleIdx = i
                if (tok.low in OFFICER_TITLE_MODS && i + 1 < tokens.size && tokens[i + 1].isWord && adjSpace(tok, tokens[i + 1])) {
                    val nextTok = tokens[i + 1]
                    val nextSplit = splitHeadWord(nextTok.low, OFFICER_TITLE_HEADS)
                    if (nextSplit != null) {
                        val afterNext = if (i + 2 < tokens.size && adjSpace(nextTok, tokens[i + 2])) tokens[i + 2] else null
                        val bareLowerRole = nextSplit.suffix.isEmpty() &&
                            !isCap(tok) &&
                            !isCap(nextTok) &&
                            afterNext != null &&
                            (isCap(afterNext) || afterNext.low in PERSON_REL_BEFORE || afterNext.low in PRE_TITLES_FULL ||
                                afterNext.low in PRE_TITLES_ABBR || afterNext.low in OFFICER_ROLE_FOLLOW_BLOCK)
                        if (!bareLowerRole) {
                            setToken(tok, capTr(tok.eff), true)
                            setToken(nextTok, formatProper(capTr(nextSplit.head), nextSplit.suffix, true), true)
                            i++
                            i++
                            continue
                        }
                    }
                }
                val oSplit = splitHeadWord(tok.low, OFFICER_TITLE_HEADS)
                if (oSplit != null) {
                    val afterTok = if (i + 1 < tokens.size && adjSpace(tok, tokens[i + 1])) tokens[i + 1] else null
                    val bareLowerRole = oSplit.suffix.isEmpty() &&
                        !isCap(tok) &&
                        afterTok != null &&
                        (isCap(afterTok) || afterTok.low in PERSON_REL_BEFORE || afterTok.low in PRE_TITLES_FULL ||
                            afterTok.low in PRE_TITLES_ABBR || afterTok.low in OFFICER_ROLE_FOLLOW_BLOCK)
                    if (!bareLowerRole) {
                        setToken(tokens[titleIdx], formatProper(capTr(oSplit.head), oSplit.suffix, true), true)
                    }
                }
                i++
            }
        }

        // STEP 6b: compositional geographic / landmark / state / event phrases ("Sapanca gölü", "Kore savaşı").
        fun step6bGeo() {
            for (i in 1 until tokens.size) {
                val tok = tokens[i]
                if (!tok.isWord || tok.locked) continue
                val prev = tokens[i - 1]
                if (!prev.isWord || !adjSpace(prev, tok) || prev.low.contains("'") || prev.raw.contains("'") ||
                    prev.raw.contains("’") || prev.gapBefore.endsWith("-")
                ) {
                    continue
                }
                if (!splitHeadWord(prev.low, INSTITUTION_HEADS)?.suffix.isNullOrEmpty()) continue
                if (isAllCaps(prev)) continue

                val geoSplit = splitHeadWord(tok.low, GEO_HEADS)
                val stateSplit = if (geoSplit == null) splitHeadWord(tok.low, STATE_HEADS) else null
                val eventSplit = if (geoSplit == null && stateSplit == null) splitHeadWord(tok.low, EVENT_HEADS) else null
                val headSplit: HeadSplit = geoSplit ?: stateSplit ?: eventSplit ?: continue
                if (isCap(tok) && !headSplit.hadApostrophe) continue
                if (!isCap(tok) && isCap(prev) && COPULA_DIR.containsMatchIn(headSplit.suffix)) continue
                if (headSplit.head == "kenti" && prev.low != "antik") continue
                if ((headSplit.head == "boğazı" || headSplit.head == "sokağı") && !known.givenNameFor(prev.low).isNullOrEmpty() &&
                    known.nameEntry(prev.low) == null
                ) {
                    continue
                }

                var startIdx = i
                var hasStrongProperAnchor = false
                var hasCapAnchor = false
                var j = i - 1
                while (j >= maxOf(0, i - 4)) {
                    val cur = tokens[j]
                    val right = tokens[j + 1]
                    if (!cur.isWord || !adjSpace(cur, right) || cur.low.contains("'") || cur.raw.contains("'") ||
                        cur.raw.contains("’") || cur.gapBefore.endsWith("-")
                    ) {
                        break
                    }
                    if (!splitHeadWord(cur.low, INSTITUTION_HEADS)?.suffix.isNullOrEmpty()) break
                    val lw = cur.low
                    val ne = lookupName(lw, sentenceHasAsciiFixes)
                    if (ne != null && !ne.noApos && lw !in NON_INST_PREFIX) {
                        hasStrongProperAnchor = true
                        startIdx = j
                        j--
                        continue
                    }
                    if (cur.locked && lw !in NON_INST_PREFIX) {
                        hasStrongProperAnchor = true
                        startIdx = j
                        j--
                        continue
                    }
                    if (isCap(cur) && !cur.atStart && lw !in NON_INST_PREFIX && !isAllCaps(cur)) {
                        hasCapAnchor = true
                        startIdx = j
                        j--
                        continue
                    }
                    if (lw in GEO_MODIFIERS) {
                        if (j == i - 1 && (lw == "büyük" || lw == "küçük" || lw == "yeni" || lw == "eski" || lw == "devlet" || lw == "uluslararası")) {
                            break
                        }
                        startIdx = j
                        j--
                        continue
                    }
                    if (j == i - 1 && cur.atStart && capShare(lw) >= 0.5 && lw !in NON_INST_PREFIX) {
                        hasCapAnchor = true
                        startIdx = j
                        j--
                        continue
                    }
                    break
                }

                if (startIdx >= i) continue
                if (startIdx > 0 && tokens[startIdx - 1].low == "bir") continue
                val strictHead = headSplit.head in STRICT_KNOWN_GEO_HEADS
                if (if (strictHead) !hasStrongProperAnchor else !(hasStrongProperAnchor || hasCapAnchor)) continue
                if (startIdx == i - 1 && prev.low in NON_INST_PREFIX) continue
                val pl = prev.low
                if (headSplit.head == "mahallesi" && startIdx == i - 1 &&
                    (pl == "yahudi" || pl == "ermeni" || pl == "rum" || pl == "türk" || pl == "yunan" || pl == "arap" || pl == "kürt" ||
                        pl == "çin" || pl == "italyan" || pl == "fransız" || pl == "alman")
                ) {
                    continue
                }
                if ((headSplit.head == "istasyonu" || headSplit.head == "havaalanı" || headSplit.head == "havalimanı") &&
                    startIdx == i - 1 &&
                    (pl == "tren" || pl == "metro" || pl == "tramvay" || pl == "otobüs" || pl == "uluslararası")
                ) {
                    continue
                }

                for (jj in startIdx until i) {
                    val cur = tokens[jj]
                    if (cur.locked) continue
                    val ne = lookupName(cur.low, sentenceHasAsciiFixes)
                    setToken(cur, ne?.name ?: capTr(cur.eff), true)
                }
                setToken(tok, formatProper(capTr(headSplit.head), headSplit.suffix, true), true)
            }
        }

        // STEP 7a: abbreviated title chains before a person name ("prof. dr. halil inalcık'ın").
        fun step7aAbbrevTitles() {
            var i = 0
            while (i < tokens.size - 1) {
                val t0 = tokens[i]
                if (!t0.isWord || t0.low !in PRE_TITLES_ABBR) { i++; continue }
                var endTitle = i
                while (endTitle + 1 < tokens.size && adjDotSpace(tokens[endTitle], tokens[endTitle + 1]) && tokens[endTitle + 1].low in PRE_TITLES_ABBR) {
                    endTitle++
                }
                var uyesiIdx = -1
                var nameIdx = endTitle + 1
                if (nameIdx + 1 < tokens.size &&
                    (tokens[endTitle].low == "öğr" || tokens[endTitle].low == "ogr") &&
                    adjDotSpace(tokens[endTitle], tokens[nameIdx]) &&
                    tokens[nameIdx].low == "üyesi" &&
                    adjSpace(tokens[nameIdx], tokens[nameIdx + 1])
                ) {
                    uyesiIdx = nameIdx
                    nameIdx += 1
                } else if (nameIdx >= tokens.size || !adjDotSpace(tokens[endTitle], tokens[nameIdx])) {
                    i++
                    continue
                }
                val firstTok = tokens[nameIdx]
                val g = resolveGivenName(firstTok)
                    ?: resolveSurname(firstTok, false)
                    ?: known.nameEntry(firstTok.low)?.let { ne -> if (!ne.noApos) NameRes(ne.name, "", false) else null }
                val firstIsPerson = g != null || (isCap(firstTok) && !firstTok.atStart)
                if (!firstIsPerson) { i++; continue }

                if (i > 0 && adjSpace(tokens[i - 1], t0) && (tokens[i - 1].low in PRE_TITLES_FULL || tokens[i - 1].low == "sayın")) {
                    setToken(tokens[i - 1], capTr(tokens[i - 1].eff), true)
                }
                for (k in i..endTitle) setToken(tokens[k], capTr(tokens[k].eff), true)
                if (uyesiIdx != -1) setToken(tokens[uyesiIdx], "Üyesi", true)
                if (g != null && !firstTok.locked) setToken(firstTok, formatProper(g.display, g.suffix, true), true)
                val surIdx = nameIdx + 1
                if (surIdx < tokens.size && adjSpace(firstTok, tokens[surIdx]) && (g == null || g.suffix.isEmpty())) {
                    val surTok = tokens[surIdx]
                    val sur = resolveSurname(surTok, true)
                    if (sur != null && !surTok.locked) {
                        setToken(surTok, formatProper(sur.display, sur.suffix, true), true)
                    } else if (!surTok.locked && surTok.isWord && !isCap(surTok) && surTok.low.contains("'")) {
                        val ap = surTok.low.indexOf('\'')
                        setToken(surTok, capTr(surTok.eff.substring(0, ap)) + surTok.eff.substring(ap), true)
                    }
                }
                i = if (uyesiIdx != -1) uyesiIdx else endTitle
                i++
            }
        }

        // STEP 7b: pre-nominal full titles / ranks ("bayan elif tan", "cumhurbaşkanı ismet inönü'nün").
        fun step7bFullTitles() {
            for (i in 0 until tokens.size - 1) {
                val titleTok = tokens[i]
                if (!titleTok.isWord || titleTok.low !in PRE_TITLES_FULL) continue
                val nextTok = tokens[i + 1]
                if (!nextTok.isWord || !adjSpace(titleTok, nextTok)) continue
                val tl = titleTok.low
                val g = resolveGivenName(nextTok)
                    ?: (if (tl == "bay" || tl == "bayan" || tl == "doktor" || tl == "avukat" || tl == "profesör" || tl == "albay" ||
                            tl == "komiser" || tl == "kaptan"
                        ) resolveSurname(nextTok, false) else null)
                    ?: continue
                val surTok = if (i + 2 < tokens.size && adjSpace(nextTok, tokens[i + 2])) tokens[i + 2] else null
                val sur = if (g.suffix.isEmpty() && surTok != null) resolveSurname(surTok, true) else null
                val strongFirst = known.nameEntry(lowerTr(g.display)) != null ||
                    sur != null ||
                    tl == "bay" || tl == "bayan" || tl == "mimar" || tl == "gazi" || tl == "albay" || tl == "kaymakam" ||
                    tl == "hâkim" || tl == "hakim" || tl == "savcı" || tl == "başsavcı" || tl == "kaptan" || tl == "başkomiser" ||
                    tl == "komiser" || tl == "büyükelçi" || tl == "başhekim" || tl == "cumhurbaşkanı"
                if (!strongFirst) continue

                if (i > 0 && adjSpace(tokens[i - 1], titleTok)) {
                    val pl = tokens[i - 1].low
                    if (pl == "belediye" || pl == "genel" || pl == "bölüm" || pl == "okul" || pl == "meclis" || pl == "cumhuriyet" ||
                        pl == "dışişleri" || pl == "içişleri" || pl == "sağlık" || pl == "adalet" || pl == "maliye" || pl == "savunma"
                    ) {
                        setToken(tokens[i - 1], capTr(tokens[i - 1].eff), true)
                    }
                }
                setToken(titleTok, capTr(titleTok.eff), true)
                if (!nextTok.locked) setToken(nextTok, formatProper(g.display, g.suffix, true), true)
                if (sur != null && surTok != null && !surTok.locked) {
                    setToken(surTok, formatProper(sur.display, sur.suffix, true), true)
                }
            }
        }

        // STEP 7c: vocative & formal "Sayın + <OfficialTitle | PersonName>".
        fun step7cSayin() {
            for (i in 0 until tokens.size - 1) {
                val sayin = tokens[i]
                val role = tokens[i + 1]
                if (!sayin.isWord || !role.isWord || sayin.low != "sayın" || !adjSpace(sayin, role)) continue
                val roleSplit = splitHeadWord(role.low, SAYIN_TITLES)
                if (role.low in SAYIN_TITLES) {
                    if (!sayin.locked) setToken(sayin, "Sayın", true)
                    setToken(role, capTr(role.eff), true)
                    for (k in i + 2..minOf(i + 3, tokens.size - 1)) {
                        if (!adjSpace(tokens[k - 1], tokens[k])) break
                        val w = tokens[k].low
                        if (w in SAYIN_TITLES || w in SAYIN_COMPOUND_TAIL) {
                            setToken(tokens[k], capTr(tokens[k].eff), true)
                        } else {
                            val tailSplit = splitHeadWord(w, SAYIN_COMPOUND_TAIL)
                            if (tailSplit != null) setToken(tokens[k], formatProper(capTr(tailSplit.head), tailSplit.suffix, true), true)
                            break
                        }
                    }
                } else if (roleSplit != null && roleSplit.suffix.isNotEmpty()) {
                    if (!sayin.locked) setToken(sayin, "Sayın", true)
                    setToken(role, formatProper(capTr(roleSplit.head), roleSplit.suffix, true), true)
                } else if (role.low in SAYIN_COMPOUND_FIRST && i + 2 < tokens.size && adjSpace(role, tokens[i + 2])) {
                    val t2 = tokens[i + 2]
                    val t2Split = splitHeadWord(t2.low, SAYIN_COMPOUND_TAIL) ?: splitHeadWord(t2.low, SAYIN_TITLES)
                    if (t2.low in SAYIN_TITLES || t2.low in SAYIN_COMPOUND_TAIL || t2Split != null) {
                        if (!sayin.locked) setToken(sayin, "Sayın", true)
                        setToken(role, capTr(role.eff), true)
                        if (t2Split != null && t2Split.suffix.isNotEmpty()) {
                            setToken(t2, formatProper(capTr(t2Split.head), t2Split.suffix, true), true)
                        } else {
                            setToken(t2, capTr(t2.eff), true)
                            if (i + 3 < tokens.size && adjSpace(t2, tokens[i + 3])) {
                                val t3 = tokens[i + 3]
                                val t3Split = splitHeadWord(t3.low, SAYIN_COMPOUND_TAIL)
                                if (t3.low in SAYIN_COMPOUND_TAIL) setToken(t3, capTr(t3.eff), true)
                                else if (t3Split != null) setToken(t3, formatProper(capTr(t3Split.head), t3Split.suffix, true), true)
                            }
                        }
                    }
                } else {
                    val g = resolveGivenName(role)
                    if (g != null && (known.nameEntry(lowerTr(g.display)) != null || lowerTr(g.display) !in COMMON_GIVEN_ADJECTIVES)) {
                        if (!sayin.locked) setToken(sayin, "Sayın", true)
                        if (!role.locked) setToken(role, formatProper(g.display, g.suffix, true), true)
                        if (g.suffix.isEmpty() && i + 2 < tokens.size && adjSpace(role, tokens[i + 2])) {
                            val surTok = tokens[i + 2]
                            val sur = resolveSurname(surTok, true)
                            if (sur != null && !surTok.locked) setToken(surTok, formatProper(sur.display, sur.suffix, true), true)
                        }
                    }
                }
            }
        }

        // STEP 7d: post-nominal honorifics & titles ("Ayşe hanım", "orhan beyde", "Ahmet hocaya").
        fun step7dHonorifics() {
            for (i in 1 until tokens.size) {
                val honTok = tokens[i]
                if (!honTok.isWord || honTok.locked) continue
                val honSplit = splitHonorific(honTok.low)
                val postTitleSplit = if (honSplit == null) splitPostTitle(honTok.low) else null
                val hSplit = honSplit ?: postTitleSplit ?: continue
                val prev = tokens[i - 1]
                if (!prev.isWord || !adjSpace(prev, honTok)) continue

                if (postTitleSplit != null) {
                    val afterTok = if (i + 1 < tokens.size && adjSpace(honTok, tokens[i + 1])) tokens[i + 1] else null
                    if (postTitleSplit.suffix.isEmpty() && afterTok != null && afterTok.low in PREDICATE_AFTER_BARE_TITLE) continue
                    val prevIsStrongPerson = (known.givenNameFor(prev.low) != null && prev.low !in COMMON_GIVEN_ADJECTIVES) ||
                        (known.nameEntry(prev.low) != null && known.givenNameFor(prev.low) != null)
                    if (!prevIsStrongPerson) continue
                    if ((postTitleSplit.head == "han" || postTitleSplit.head == "şah") &&
                        postTitleSplit.suffix.isEmpty() &&
                        !isCap(prev) &&
                        known.givenNameFor(prev.low).isNullOrEmpty()
                    ) {
                        continue
                    }
                }

                if ((hSplit.suffix == "ı" || hSplit.suffix == "i") && !hSplit.hadApostrophe) {
                    if (known.givenNameFor(prev.low).isNullOrEmpty()) continue
                    val afterHon = if (i + 1 < tokens.size && adjSpace(honTok, tokens[i + 1])) tokens[i + 1] else null
                    if (afterHon != null && (!known.givenNameFor(afterHon.low).isNullOrEmpty() || isCap(afterHon))) continue
                }

                val prevDisp = known.givenNameFor(prev.low)
                    ?: known.surnameFor(prev.low)
                    ?: known.ambigNameFor(prev.low)
                    ?: (if (known.nameEntry(prev.low) != null && !known.nameEntry(prev.low)!!.noApos) known.nameFor(prev.low) else null)
                    ?: (if (isCap(prev) && !prev.atStart && prev.low !in NON_INST_PREFIX && prev.low !in PRE_TITLES_FULL) prev.eff else null)
                if (prevDisp.isNullOrEmpty() || prev.low in NON_INST_PREFIX || prev.low in PRE_TITLES_FULL) continue
                val pl = prev.low
                if (pl == "sayın" || pl == "genç" || pl == "yaşlı" || pl == "güzel" || pl == "küçük" || pl == "büyük" ||
                    pl == "sevgili" || pl == "değerli" || pl == "kibar" || pl == "efendi"
                ) {
                    continue
                }

                if (!prev.locked) setToken(prev, prevDisp, true)
                if (i >= 2 && adjSpace(tokens[i - 2], prev) && !tokens[i - 2].locked) {
                    val p2 = tokens[i - 2]
                    val p2Disp = known.givenNameFor(p2.low) ?: known.nameFor(p2.low)
                    if (!p2Disp.isNullOrEmpty() && p2.low !in NON_INST_PREFIX && (isCap(p2) || known.surnameFor(prev.low) != null)) {
                        setToken(p2, p2Disp, true)
                    }
                }
                setToken(honTok, formatProper(hSplit.displayHead, hSplit.suffix, true), true)
            }
        }

        // STEP 7e: kinship cue ("tülay ablama"): the preceding person name gets capitalized.
        fun step7eKinship() {
            for (i in 1 until tokens.size) {
                val kin = tokens[i]
                if (!kin.isWord || !isKinshipWord(kin.low)) continue
                val prev = tokens[i - 1]
                if (!prev.isWord || prev.locked || !adjSpace(prev, kin)) continue
                val disp = known.givenNameFor(prev.low) ?: known.nameFor(prev.low)
                if (!disp.isNullOrEmpty() && prev.low !in NON_INST_PREFIX && prev.low !in COMMON_GIVEN_ADJECTIVES &&
                    prev.low != "küçük" && prev.low != "büyük" && prev.low != "sevgili" && prev.low != "canım"
                ) {
                    setToken(prev, disp, true)
                }
            }
        }

        // STEP 7f: relationship/occupation descriptor before a person name ("arkadaşım melek").
        fun step7fRelations() {
            for (i in 0 until tokens.size - 1) {
                val rel = tokens[i]
                if (!rel.isWord || rel.low !in PERSON_REL_BEFORE) continue
                val nameTok = tokens[i + 1]
                if (!nameTok.isWord || !adjSpace(rel, nameTok)) continue
                val g = resolveGivenName(nameTok) ?: continue
                val surTok = if (g.suffix.isEmpty() && i + 2 < tokens.size && adjSpace(nameTok, tokens[i + 2])) tokens[i + 2] else null
                val sur = if (surTok != null) resolveSurname(surTok, true) else null
                val bareLow = lowerTr(g.display)
                if (g.suffix.isEmpty() && sur == null && bareLow in COMMON_GIVEN_ADJECTIVES && bareLow !in REL_NAME_OK) continue
                if (!nameTok.locked) setToken(nameTok, formatProper(g.display, g.suffix, true), true)
                if (sur != null && surTok != null && !surTok.locked) {
                    setToken(surTok, formatProper(sur.display, sur.suffix, true), true)
                }
            }
        }

        // STEP 7g: media / publication titles ("varlık dergisine") & an author's classic novel.
        fun step7gMedia() {
            for (i in 1 until tokens.size) {
                val tok = tokens[i]
                if (!tok.isWord) continue
                val prev = tokens[i - 1]
                if (prev.isWord && !prev.locked && adjSpace(prev, tok) && isMediaTypeWord(tok.low)) {
                    if (prev.low in SINGLE_WORD_PUBLICATIONS) setToken(prev, capTr(prev.low), true)
                }
                if (prev.isWord && adjSpace(prev, tok) && isCap(prev) && AUTHOR_GEN.containsMatchIn(prev.low)) {
                    for (work in SINGLE_WORD_WORKS) {
                        if (!tok.low.startsWith(work) || tok.low.length <= work.length) continue
                        val suf = tok.low.substring(work.length)
                        if (!PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) || !isPhonologicallyValidProperSuffix(work, suf)) continue
                        val hasReadingCtx = tokens.withIndex().any { (idx, t) -> idx != i && t.isWord && READING_CTX_RE.containsMatchIn(t.low) }
                        if (hasReadingCtx) {
                            setToken(tok, "${capTr(work)}'$suf", true)
                            break
                        }
                    }
                }
            }
        }

        // STEP 7h: [FirstName] + [Surname] & [PersonName] ile/ve [PersonName].
        fun step7hPersonChains() {
            var i = 0
            while (i < tokens.size - 1) {
                val t1 = tokens[i]
                val t2 = tokens[i + 1]
                if (!t1.isWord || !t2.isWord || !adjSpace(t1, t2)) { i++; continue }

                // Case 1
                val t1Uncond = known.nameEntry(t1.low)
                val t1Given = known.givenNameFor(t1.low)
                val t1StrongFirst = (t1Uncond != null && !t1Uncond.noApos && t1Given != null) ||
                    (t1Given != null && isCap(t1) && !t1.atStart) ||
                    (t1.locked && t1Given != null)

                if (t1StrongFirst && !t2.locked) {
                    val sur = resolveSurname(t2, true)
                    if (sur != null) {
                        val nextTok = if (i + 2 < tokens.size && adjSpace(t2, tokens[i + 2])) tokens[i + 2] else null
                        var blocked = false
                        if (sur.isCommon) {
                            if (nextTok != null && nextTok.low in COMMON_OBJECT_AFTER_SURNAME_VERBS) blocked = true
                            if (sur.suffix.isEmpty() && nextTok != null && lexPair(t2.low, nextTok.low) >= 25 && nextTok.low !in NON_INST_PREFIX) blocked = true
                            if (t1.atStart && t1Uncond == null) blocked = true
                        }
                        if (!blocked) {
                            if (!t1.locked) setToken(t1, t1Uncond?.name ?: t1Given!!, true)
                            setToken(t2, formatProper(sur.display, sur.suffix, true), true)
                            i += 2
                            continue
                        }
                    }
                }

                // Case 2
                if (!t1.locked && !t1Given.isNullOrEmpty() && t1.low.length >= 3 && t1.low != t2.low && t1.low !in NON_INST_PREFIX) {
                    val prevTok1 = if (i > 0 && adjSpace(tokens[i - 1], t1)) tokens[i - 1] else null
                    val nextTok2 = if (i + 2 < tokens.size && adjSpace(t2, tokens[i + 2])) tokens[i + 2] else null
                    val t1IsAmbigCommon = known.nameEntry(t1.low) == null && isMorphWord(t1.low)
                    val phraseBeforeBlocked = t1IsAmbigCommon && prevTok1 != null && !isCap(prevTok1) && lexPair(prevTok1.low, t1.low) >= 20
                    val beforeFullCapName = t1IsAmbigCommon && isCap(t2) && nextTok2 != null && isCap(nextTok2) && !isAllCaps(nextTok2)
                    val surUnambig = if (phraseBeforeBlocked || beforeFullCapName) null else resolveSurname(t2, false)
                    val t2Base = t2.low.split("'")[0]
                    val t2AlreadyCapSur = !phraseBeforeBlocked &&
                        !beforeFullCapName &&
                        isCap(t2) &&
                        !t2.atStart &&
                        known.surnameFor(t2Base) != null &&
                        !(t1IsAmbigCommon && known.givenNameFor(t2Base) != null)
                    if (surUnambig != null || t2AlreadyCapSur) {
                        setToken(t1, t1Given, true)
                        if (surUnambig != null && !t2.locked) {
                            setToken(t2, formatProper(surUnambig.display, surUnambig.suffix, true), true)
                        }
                    } else if (capShare(t1.low) >= 0.55 && !t2.locked) {
                        val surAny = resolveSurname(t2, true)
                        if (surAny != null) {
                            val nextTok = if (i + 2 < tokens.size && adjSpace(t2, tokens[i + 2])) tokens[i + 2] else null
                            val nextBlocks = surAny.isCommon &&
                                nextTok != null &&
                                (nextTok.low in COMMON_OBJECT_AFTER_SURNAME_VERBS ||
                                    (surAny.suffix.isEmpty() && lexPair(t2.low, nextTok.low) >= 25 && nextTok.low !in NON_INST_PREFIX))
                            if (!nextBlocks) {
                                setToken(t1, t1Given, true)
                                setToken(t2, formatProper(surAny.display, surAny.suffix, true), true)
                            }
                        }
                    }
                }

                // Case 3: coordination "[PersonName] (ile|ve) [PersonName]".
                if (i + 2 < tokens.size && (t2.low == "ile" || t2.low == "ve") && adjSpace(t2, tokens[i + 2])) {
                    val t3 = tokens[i + 2]
                    val t1IsPerson = (known.givenNameFor(t1.low) != null && (known.nameEntry(t1.low) != null || isCap(t1) || t1.locked)) ||
                        (t1.atStart && known.givenNameFor(t1.low) != null && capShare(t1.low) >= 0.55)
                    val t3IsPerson = known.givenNameFor(t3.low) != null && (known.nameEntry(t3.low) != null || isCap(t3) || t3.locked)
                    val t1GivenDisp = known.givenNameFor(t1.low)
                    val t3GivenDisp = known.givenNameFor(t3.low)
                    if (t1IsPerson && !t3GivenDisp.isNullOrEmpty() && !t3.locked) {
                        val nextTok = if (i + 3 < tokens.size && adjSpace(t3, tokens[i + 3])) tokens[i + 3] else null
                        val idiomBlock = known.ambigNameFor(t3.low) != null &&
                            nextTok != null &&
                            (nextTok.low in COMMON_OBJECT_AFTER_SURNAME_VERBS || lexPair(t3.low, nextTok.low) >= 40)
                        if (!idiomBlock) {
                            if (!t1.locked && !t1GivenDisp.isNullOrEmpty()) setToken(t1, t1GivenDisp, true)
                            setToken(t3, t3GivenDisp, true)
                            if (nextTok != null && !nextTok.locked) {
                                val sur = resolveSurname(nextTok, true)
                                if (sur != null) {
                                    val afterSur = if (i + 4 < tokens.size && adjSpace(nextTok, tokens[i + 4])) tokens[i + 4] else null
                                    val surBlocked = sur.isCommon &&
                                        afterSur != null &&
                                        (afterSur.low in COMMON_OBJECT_AFTER_SURNAME_VERBS || lexPair(nextTok.low, afterSur.low) >= 25)
                                    if (!surBlocked) setToken(nextTok, formatProper(sur.display, sur.suffix, true), true)
                                }
                            }
                        }
                    } else if (t3IsPerson && !t1GivenDisp.isNullOrEmpty() && !t1.locked && t1.low !in NON_INST_PREFIX) {
                        setToken(t1, t1GivenDisp, true)
                    }
                }
                i++
            }
        }

        // STEP 8: single-word proper names, acronyms, languages, non-softening ambiguous inflections.
        fun step8SingleWords() {
            for (i in tokens.indices) {
                val tok = tokens[i]
                if (!tok.isWord || tok.locked) continue
                if (isAllCaps(tok) || isMixedInnerCap(tok)) continue

                val low = tok.low
                val prevTok = if (i > 0) tokens[i - 1] else null
                val nextTok = if (i + 1 < tokens.size) tokens[i + 1] else null

                // 8-apos: unresolved lowercase ambiguous stem'suffix (deferred from Step 4 W6 #4).
                if (low.contains("'")) {
                    if (!isCap(tok)) {
                        val apos = low.indexOf('\'')
                        val lowStem = low.substring(0, apos)
                        val lowSuf = low.substring(apos + 1)
                        val ambDisp = known.ambigNameFor(lowStem)
                        if (!ambDisp.isNullOrEmpty() && lowSuf.isNotEmpty()) {
                            val softCommon = joinWithoutApostrophe(tok.eff.substring(0, apos), tok.eff.substring(apos + 1), isMorphWord)
                            val (leftRaw, rightRaw) = buildContextAround(i)
                            val q = AmbigCandidateQuery(
                                start = tok.start, end = tok.end, base = lowStem, displayBase = ambDisp, suffix = lowSuf,
                                hadApostrophe = true, atStart = tok.atStart, isGiven = known.givenNameFor(lowStem) != null,
                                commonCand = softCommon, properCand = "$ambDisp'$lowSuf", leftRaw = leftRaw, rightRaw = rightRaw,
                            )
                            resources.collectAmbig?.add(q)
                            val dis = resources.disambiguateAmbig
                            if (dis != null) {
                                val decided = dis(q)
                                if (!decided.isNullOrEmpty()) setToken(tok, decided, true)
                            }
                        }
                    }
                    continue
                }

                // 8a. contextual rules for "hindistan", "alman", "alevi", "aliye".
                if (low == "hindistan" && (nextTok == null || !nextTok.low.startsWith("ceviz"))) {
                    setToken(tok, "Hindistan", true)
                    continue
                }
                if (low.startsWith("hindistan") && low.length > 9 && (!isCap(tok) || tok.atStart)) {
                    val hSuf = low.substring(9)
                    if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(hSuf) && isPhonologicallyValidProperSuffix("hindistan", hSuf)) {
                        setToken(tok, "Hindistan'$hSuf", true)
                        continue
                    }
                }
                if (low == "aliye" && (!isCap(tok) || tok.atStart)) {
                    val dativeCue = nextTok != null && ALIYE_DATIVE_CUE.containsMatchIn(nextTok.low)
                    if (dativeCue) {
                        setToken(tok, "Ali'ye", true)
                        continue
                    }
                }
                if (low == "alman") {
                    val verbalNext = nextTok != null && nextTok.low in ALMAN_VERBAL_NEXT
                    val accPrev = prevTok != null && ACC_END.containsMatchIn(prevTok.low)
                    if (!verbalNext && !accPrev) {
                        setToken(tok, "Alman", true)
                        continue
                    }
                }
                if (low == "alevi") {
                    val hasSectCtx = tokens.withIndex().any { (idx, t) -> idx != i && Math.abs(idx - i) <= 4 && t.low in ALEVI_SECT_CTX }
                    if (hasSectCtx) {
                        setToken(tok, "Alevi", true)
                        continue
                    }
                }

                // 8b. Acronyms.
                val bareAcro = if (low.length >= 3) known.acronymFor(low) else null
                if (!bareAcro.isNullOrEmpty() && !isCommonWordCollision(low, low)) {
                    setToken(tok, bareAcro, true)
                    continue
                }
                if (low.length >= 4) {
                    var matchedAcro = false
                    for (cut in minOf(low.length - 1, 8) downTo 2) {
                        val base = low.substring(0, cut)
                        val suf = low.substring(cut)
                        val acro = known.acronymFor(base) ?: (if (base.length >= 3 && !isMorphWord(base)) known.asciiAcronymFor(base) else null)
                        if (acro.isNullOrEmpty()) continue
                        if (isCommonWordCollision(low, base)) continue
                        if (isPhonologicallyValidProperSuffix(base, suf, acronym = true)) {
                            setToken(tok, "$acro'$suf", true)
                            matchedAcro = true
                            break
                        }
                    }
                    if (matchedAcro) continue
                }

                // 8c. Bare unconditional proper name.
                if (!isCap(tok)) {
                    val bareName = lookupName(low, sentenceHasAsciiFixes)
                    if (bareName != null) {
                        setToken(tok, bareName.name, true)
                        continue
                    }
                }

                // 8d. Suffixed unconditional proper name.
                if (!isCap(tok) || tok.atStart) {
                    var matchedName = false
                    val allowAscii = sentenceHasAsciiFixes || !textHasTurkishMarks
                    for (cut in low.length - 1 downTo 3) {
                        val base = low.substring(0, cut)
                        val suf = low.substring(cut)
                        val entry = (if (base == "alman") ALMAN_ENTRY else lookupName(base, allowAscii)) ?: continue
                        val baseLow = lowerTr(entry.name)

                        val aposFreq = lexCount("$baseLow'$suf")
                        val wholeFreq = lexCount(low)
                        val strongProperApos = (aposFreq >= 25 && aposFreq >= wholeFreq * 5) ||
                            (!isMorphWord(low) && aposFreq >= 15 && aposFreq >= wholeFreq * 2)
                        if (!strongProperApos && isCommonWordCollision(low, baseLow) && baseLow !in LANGUAGE_NAMES &&
                            baseLow !in NO_APOS_RELIGION_OR_DERIVED
                        ) {
                            continue
                        }

                        if (entry.noApos || baseLow in LANGUAGE_NAMES || baseLow in NO_APOS_RELIGION_OR_DERIVED) {
                            if (NO_APOS_PROPER_SUFFIX_RE.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(baseLow, suf)) {
                                setToken(tok, entry.name + suf, true)
                                matchedName = true
                                break
                            }
                            continue
                        }

                        if (NON_APOSTROPHE_SUFFIX_RE.containsMatchIn(suf)) {
                            if (lexCount(low) >= 3 && capShare(low) < 0.35) continue
                            // TS: okStart = (l… || [cçs]…) && (!firstV || isPhonologicallyValidProperSuffix(...) || true): pure, so the
                            // second operand is always true.
                            val okStart = suf.startsWith("l") || CCS_START.containsMatchIn(suf)
                            if (okStart && (isMorphWord(baseLow + suf) || lexCount(baseLow + suf) >= 2 || LAR_CASE.containsMatchIn(suf))) {
                                setToken(tok, entry.name + suf, true)
                                matchedName = true
                                break
                            }
                            continue
                        }

                        if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(baseLow, suf)) {
                            setToken(tok, "${entry.name}'$suf", true)
                            matchedName = true
                            break
                        }
                        if (allowAscii) {
                            val harm = harmonizeAsciiSuffix(baseLow, suf)
                            if (harm != null) {
                                setToken(tok, "${entry.name}'$harm", true)
                                matchedName = true
                                break
                            }
                        }
                    }
                    if (matchedName) continue
                }

                // 8e. Non-softening / morphologically impossible inflections of ambiguous or given names.
                if ((!isCap(tok) || tok.atStart) &&
                    low.length >= 4 &&
                    known.givenNameFor(low).isNullOrEmpty() &&
                    known.nameEntry(low) == null &&
                    known.surnameFor(low).isNullOrEmpty() &&
                    known.ambigNameFor(low).isNullOrEmpty()
                ) {
                    var matchedNonSoft = false
                    for (cut in low.length - 1 downTo 3) {
                        val base = low.substring(0, cut)
                        val suf = low.substring(cut)
                        val isAmbig = known.ambigNameFor(base) != null
                        val ambDisp = known.ambigNameFor(base) ?: known.givenNameFor(base)
                        if (ambDisp.isNullOrEmpty()) continue
                        if (!isAmbig && !NONSOFT_SUFFIX.containsMatchIn(suf)) continue
                        val baseLow = lowerTr(ambDisp)
                        val wholeFreq = lexCount(low)
                        val aposFreq = lexCount("$baseLow'$suf")
                        if (tok.atStart && isCap(tok) && (aposFreq < 5 || aposFreq < wholeFreq * 3)) continue
                        if (wholeFreq >= 5 && aposFreq < wholeFreq * 3) continue
                        val nonCommonForm = !isMorphWord(low) || (wholeFreq == 0.0 && aposFreq >= 5)
                        if (!nonCommonForm) continue
                        if (PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(baseLow, suf)) {
                            setToken(tok, "$ambDisp'$suf", true)
                            matchedNonSoft = true
                            break
                        }
                        if (sentenceHasAsciiFixes) {
                            val harm = harmonizeAsciiSuffix(baseLow, suf)
                            if (harm != null) {
                                setToken(tok, "$ambDisp'$harm", true)
                                matchedNonSoft = true
                                break
                            }
                        }
                    }
                    if (matchedNonSoft) continue
                }

                // 8f. High-precision human-only frames + optional contextual disambiguator for ambiguous names.
                if (!isCap(tok) || tok.atStart) {
                    var ambBase: String? = null
                    var ambDisp: String? = null
                    var ambSuf = ""
                    if (!known.ambigNameFor(low).isNullOrEmpty()) {
                        ambBase = low
                        ambDisp = known.ambigNameFor(low)!!
                    } else {
                        for (cut in low.length - 1 downTo 3) {
                            val base = low.substring(0, cut)
                            val suf = low.substring(cut)
                            val disp = known.ambigNameFor(base)
                            if (disp.isNullOrEmpty()) continue
                            if (AMBIG_SPLIT_SUFFIX.containsMatchIn(suf) && isPhonologicallyValidProperSuffix(base, suf)) {
                                ambBase = base
                                ambDisp = disp
                                ambSuf = suf
                                break
                            }
                        }
                    }
                    if (!ambBase.isNullOrEmpty() && !ambDisp.isNullOrEmpty()) {
                        val isGiven = known.givenNameFor(ambBase) != null
                        if (isGiven &&
                            GEN_ONLY.containsMatchIn(ambSuf) &&
                            nextTok != null &&
                            adjSpace(tok, nextTok) &&
                            nextTok.low in HUMAN_POSSESSED_NEXT &&
                            nextTok.low != "yeni"
                        ) {
                            setToken(tok, "$ambDisp'$ambSuf", true)
                            continue
                        }
                        if (isGiven &&
                            DAT_ONLY.containsMatchIn(ambSuf) &&
                            nextTok != null &&
                            (nextTok.low == "mesaj" || nextTok.low == "söyle" || nextTok.low == "söyledim" || nextTok.low == "söyleyin" ||
                                nextTok.low == "gönderdim" || nextTok.low == "gönder" || nextTok.low == "ilettim" || nextTok.low == "sürpriz" ||
                                (nextTok.low == "de" && i + 2 < tokens.size &&
                                    (tokens[i + 2].low == "gönderdim" || tokens[i + 2].low == "söyle" || tokens[i + 2].low == "yazdım")))
                        ) {
                            setToken(tok, "$ambDisp'$ambSuf", true)
                            continue
                        }
                        if (isGiven &&
                            INS_ONLY.containsMatchIn(ambSuf) &&
                            nextTok != null &&
                            (nextTok.low == "telefonda" ||
                                nextTok.low.startsWith("buluş") ||
                                (nextTok.low == "aynı" && i + 2 < tokens.size && SAME_PLACE_CUE.containsMatchIn(tokens[i + 2].low)) ||
                                (nextTok.low == "birlikte" && i + 2 < tokens.size && TOGETHER_CUE.containsMatchIn(tokens[i + 2].low)))
                        ) {
                            setToken(tok, "$ambDisp'$ambSuf", true)
                            continue
                        }
                        val isCtxEligible = isGiven || ambBase in CTX_PLACE_BASES
                        val prevCh = atOr(text, tok.start - 1)
                        val nextCh = atOr(text, tok.end)
                        // JS "abc".includes(""): true for the empty string.
                        val isQuotedGloss = ("\"'“‘«".contains(prevCh) && "\"'”’»".contains(nextCh)) ||
                            (nextTok != null && GLOSS_NEXT.containsMatchIn(nextTok.low))
                        val base = ambBase
                        val sameStemLowerElsewhere = tokens.withIndex().any { (idx, t) ->
                            idx != i && t.isWord && !isCap(t) && (t.low == base || (t.low.startsWith(base) && isMorphWord(t.low)))
                        }
                        if (isCtxEligible && !(tok.atStart && ambSuf.isEmpty()) && !isQuotedGloss && !sameStemLowerElsewhere) {
                            val (leftRaw, rightRaw) = buildContextAround(i)
                            val commonCand = if (ambSuf.isNotEmpty()) (if (tok.atStart) capTr(ambBase + ambSuf) else ambBase + ambSuf) else ambBase
                            val properCand = if (ambSuf.isNotEmpty()) "$ambDisp'$ambSuf" else ambDisp
                            val q = AmbigCandidateQuery(
                                start = tok.start, end = tok.end, base = ambBase, displayBase = ambDisp, suffix = ambSuf,
                                hadApostrophe = false, atStart = tok.atStart, isGiven = isGiven,
                                commonCand = commonCand, properCand = properCand, leftRaw = leftRaw, rightRaw = rightRaw,
                            )
                            resources.collectAmbig?.add(q)
                            val dis = resources.disambiguateAmbig
                            if (dis != null) {
                                val decided = dis(q)
                                if (!decided.isNullOrEmpty()) {
                                    setToken(tok, decided, true)
                                    continue
                                }
                            }
                        }
                    }
                }
            }
        }

        // STEP 9: sentence-start capitalization.
        fun step9() {
            applySentenceStartCapitals(text, result, spaced)
            sortByStart(result)
        }
    }

    private val PREDICATE_AFTER_BARE_TITLE: Set<String> = linkedSetOf(
        "oldu", "olmuş", "olacak", "olmak", "olarak", "olur", "oluyor", "olsa", "olsun",
        "gibi", "değil", "mı", "mi", "mu", "mü", "var", "yok", "kalmış", "kaldı",
    )
    private val REL_NAME_OK: Set<String> = linkedSetOf(
        "melek", "ateş", "umut", "bahar", "deniz", "can", "barış", "gül", "ırmak", "özlem", "sevgi", "defne", "doruk", "pınar",
        "gönül", "aslı", "cihan", "saadet", "çiçek", "yağmur", "toprak", "bulut", "güneş", "yıldız", "kader", "nur", "ipek",
        "evren", "kaya",
    )
    private val ALIYE_DATIVE_CUE = Js.re("^(?:söyle|ver|gönder|yaz|sor|ilet|mesaj|haber|bak|uğra|telefon|git|gid|gel|dön|bırak|de|da|ulaş)")
    private val ACC_END = Js.re("(?:ini|ını|unu|ünü|yi|yı|yu|yü)$")
    private val ALMAN_ENTRY = NameEntry("Alman", 40000.0, false)
    private val LAR_CASE = Js.re("^l[ae]r(?:[ıiuü]n(?:d[ae]n?)?|d[ae]n?|[aeıiuü]|l[ae]|$)")
    private val NONSOFT_SUFFIX = Js.re("^(?:n?[ıiuü]n|[dt][ae]n?|y?l[ae]|y?[aeıiuü])$")
    private val AMBIG_SPLIT_SUFFIX = Js.re("^(?:n?[ıiuü]n|[dt][ae]n?|[dt][ae]ki|n?[ıiuü]nki|y?l[ae]|y?[aeıiuü])$")
    private val GEN_ONLY = Js.re("^(?:n?[ıiuü]n)$")
    private val DAT_ONLY = Js.re("^y?[ae]$")
    private val INS_ONLY = Js.re("^y?l[ae]$")
    private val SAME_PLACE_CUE = Js.re("^(?:oda|sınıf|otobüs|okul|ev|apartman|masa|takım|grup)")
    private val TOGETHER_CUE = Js.re("^(?:hazırl|çalış|git|gid|gel|otur|kal|yap|konuş|yürü)")
    private val GLOSS_NEXT = Js.re("^(?:anlamına|anlamında|demek|kelimesi|sözcüğü)$")
    private val CTX_PLACE_BASES: Set<String> = linkedSetOf(
        "afyon", "ağrı", "aydın", "bebek", "bodrum", "boğaz", "çeşme", "kartal", "kaş", "kemer", "konak", "mısır", "moda",
        "ordu", "tokat", "tuzla", "uşak", "van",
    )

    private fun wordEnd(text: String, start: Int): Int {
        var end = start
        while (end < text.length && WORD_CHAR.containsMatchIn(text.substring(end, end + 1))) end++
        return end
    }

    private val MINIMAL_WORD = Js.re("\\p{L}+(?:['’]\\p{L}+)?")
    private val APOSTROPHE_CHAR = Js.re("['’]")
    private val PREVIOUS_WORD = Js.re("(\\p{L}+)[^\\p{L}]*$")
    private val TITLE_BEFORE_DOT = Js.re("\\p{L}+(?=\\.\\s+\\p{L})")
    private val LEADING_WS = Js.re("^\\s+")
    private val MINIMAL_TITLES: Set<String> = linkedSetOf(
        "dr", "prof", "doç", "doc", "av", "op", "uzm", "yrd", "öğr", "ogr", "gör", "gor", "sn", "mr", "mrs", "ms",
    )

    /** Minimal proper-name & title fallback when `applySentenceRules` is called without resources (unit tests). */
    private fun applyMinimalRules(
        text: String,
        result: MutableList<Correction>,
        spaced: Set<Int>,
        isWord: (String) -> Boolean,
        nameFor: (String, Boolean) -> String?,
        stemsOf: (String) -> List<String>?,
    ) {
        for (match in MINIMAL_WORD.findAll(text)) {
            val start = match.range.first
            val word = match.value
            val end = start + word.length
            if (!LOWER.containsMatchIn(word) || HAS_LU.containsMatchIn(word)) continue
            if (WORD_CHAR.containsMatchIn(atOr(text, start - 1)) || precededByAddress(text, start)) continue
            if (continuesAsAddress(text, end) && end !in spaced) continue
            if (NUM_OR_UNDERSCORE.containsMatchIn(atOr(text, end))) continue
            if (covering(result, start, end) != -1) continue
            val apostrophe = APOSTROPHE_CHAR.find(word)?.range?.first ?: -1
            var replacement: String? = null
            if (apostrophe > 0) {
                val name = nameFor(word.substring(0, apostrophe), false)
                if (!name.isNullOrEmpty()) replacement = name + word.substring(apostrophe)
            } else {
                replacement = nameFor(word, false)
                val previous = PREVIOUS_WORD.find(text.substring(maxOf(0, start - 40), start))?.groupValues?.get(1)
                val foreignBefore = previous != null && !STARTS_LU.containsMatchIn(previous) && !isWord(lowerTr(previous))
                if (replacement.isNullOrEmpty() && word.length >= 5 && !foreignBefore) {
                    for (cut in word.length - 1 downTo 3) {
                        val rest = word.substring(cut)
                        if (rest !in FALLBACK_NAME_SUFFIXES) continue
                        val base = word.substring(0, cut)
                        val name = nameFor(base, true)
                        val stems = if (!name.isNullOrEmpty()) stemsOf(word) else null
                        val unknown = stems == null || stems.isEmpty()
                        if (if (unknown) isWord(word) else stems!!.any { stem -> stem != base }) {
                            if (!name.isNullOrEmpty()) break
                            continue
                        }
                        if (!name.isNullOrEmpty()) {
                            replacement = if (NO_APOSTROPHE_NAME.containsMatchIn(name)) name + rest else "$name'$rest"
                            break
                        }
                    }
                }
            }
            if (!replacement.isNullOrEmpty() && replacement != word) {
                result.add(Correction(start, end, word, replacement, CandidateKind.PUNCT, 6.0))
            }
        }
        sortByStart(result)

        for (match in TITLE_BEFORE_DOT.findAll(text)) {
            val start = match.range.first
            val word = match.value
            val end = start + word.length
            if (word !in MINIMAL_TITLES || WORD_CHAR.containsMatchIn(atOr(text, start - 1))) continue
            val nextStart = end + 1 + LEADING_WS.find(text.substring(end + 1))!!.value.length
            val nextFix = result.firstOrNull { it.start == nextStart }
            val nextText = nextFix?.replacement ?: text.substring(nextStart)
            if (!STARTS_LU.containsMatchIn(nextText) || covering(result, start, end) != -1) continue
            result.add(Correction(start, end, word, capitalize(word), CandidateKind.PUNCT, 6.0))
        }
        sortByStart(result)
    }

    private val LEAD = Js.re("^[\\s\"'“‘«(\\[]*")
    private val SENTENCE_GAP = Js.re("([.!?…]+)([\"'”’»)\\]]*)(\\s+)([\"'“‘«(\\[]*)")

    /** Capitalizes lowercase sentence-initial words (merging into existing single-word fixes at that offset). */
    private fun applySentenceStartCapitals(text: String, result: MutableList<Correction>, spaced: Set<Int>) {
        val starts = ArrayList<Int>()
        val lead = LEAD.find(text)
        starts.add(lead?.value?.length ?: 0)
        for (match in SENTENCE_GAP.findAll(text)) {
            val punctStart = match.range.first
            val punctEnd = punctStart + match.groupValues[1].length
            if (!endsSentence(text, punctStart, punctEnd)) continue
            if (match.groupValues[2].isNotEmpty()) continue
            val nextStart = match.range.first + match.value.length
            if (match.groupValues[4].contains("(")) {
                val closeParen = text.indexOf(")", nextStart)
                if (closeParen != -1 && at(text, closeParen + 1) == ".") continue
            }
            starts.add(nextStart)
        }
        for (start in starts) {
            if (!LOWER.containsMatchIn(atOr(text, start))) continue
            val end = wordEnd(text, start)
            val word = text.substring(start, end)
            if (word.isEmpty() || HAS_N.containsMatchIn(word) || HAS_LU.containsMatchIn(word)) continue
            if (word.length == 1 && word != "o") continue
            if (end !in spaced && continuesAsAddress(text, end)) continue
            val index = covering(result, start, end)
            if (index == -1) {
                result.add(Correction(start, end, word, capitalize(word), CandidateKind.PUNCT, 6.0))
                continue
            }
            val existing = result[index]
            if (existing.start == start && LOWER.containsMatchIn(existing.replacement)) {
                result[index] = existing.copy(replacement = capitalize(existing.replacement))
            }
        }
    }
}
