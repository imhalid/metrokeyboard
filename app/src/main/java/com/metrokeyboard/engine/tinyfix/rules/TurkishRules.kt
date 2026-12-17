package com.metrokeyboard.engine.tinyfix.rules

import com.metrokeyboard.engine.tinyfix.Js
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr

/** Port of tinyfix-tr src/rules/turkish-rules.ts. Regexes keep the JS sources (compiled through [Js.re]). */
object TurkishRules {
    /** Words that are written apart from the word before them and follow its vowels. */
    val QUESTION = Js.re("^(m[iıuü])(y?[iıuü]m|s[iıuü]n|y?[iıuü]z|s[iıuü]n[iıuü]z|d[iıuü]r|d[iıuü]|ym[iıuü]ş|ys[ae]|yd[iıuü]|yken)?$")
    val ALSO = Js.re("^(d[ae])$")

    val NO_LOCATIVE_AFTER =
        Js.re("(s[ıiuü]|s[ıiuü]n[aeıiuü]|l[ae]r[ıi]n[aeıiuü]|l[ae]r[ae]|m[ae]y[ıi]|yl[ae]|s[ae]l[ae]r|[ıiuü]ğ[ıiuü]|[dt][ae]|n[ıiuü]n|yor|m[ıiuü]ş|[ae]c[ae]k|[dt][ıiuü]|[dt][ıiuü]r|[dt][ıiuü]k|s[ae]|m[ae]l[ıi])$")

    val STRONG_NO_LOCATIVE_AFTER =
        Js.re("(?:l[ae]rd[ae]|[ıiuü]nd[ae]|s[ıiuü]nd[ae]|s[ıiuü]n[aeıiuü]|l[ae]r[ıi]n[aeıiuü]|l[ae]r[ıi]|l[ae]r[ae]|m[ae]y[ıi]|yl[ae]|s[ae]l[ae]r|[ıiuü]ğ[ıiuü]|yor|m[ıiuü]ş|[ae]c[ae]k|m[ae]l[ıi])$")

    val FINITE =
        Js.re("(yor(?:um|sun|uz|sunuz|lar|du)?|m[ıiuü]ş(?:t[ıiuü]r)?|[ae]c[ae]k|[dt][ıiuü]|[dt][ıiuü]r|[dt][ıiuü]k|[dt][ıiuü]m|[dt][ıiuü]n|m[ae]l[ıi]|s[ae]|[ae]r(?:[ıi]m|l[ae]r)?|[ıiuü]r(?:[ıiuü]m|l[ae]r)?|öyle|böyle|şöyle)$")

    val NEVER_ALONE: Set<String> = linkedSetOf(
        "dir", "dır", "dur", "dür", "tir", "tır", "tur", "tür",
        "ler", "lar", "dı", "di", "du", "dü", "ti", "tı", "tu", "tü",
        "in", "ın", "un", "ün", "e", "a", "i", "ı", "u", "ü", "le", "la",
    )

    val JOIN_FIRST: Set<String> = linkedSetOf(
        "bir", "her", "hiç", "ya", "hep", "kimi", "öbür", "birbiri",
        "halbu", "oysa", "madem", "sanki", "meğer",
    )

    val JOIN_SECOND: Set<String> = linkedSetOf(
        "de", "da", "te", "ta", "den", "dan", "ten", "tan",
        "ki", "deki", "daki", "teki", "taki",
    )

    val SOMBAHCEMI_KI: Set<String> = linkedSetOf("oysa", "halbu", "madem", "meğer")

    val TE_TA_SKIP: Set<String> = linkedSetOf(
        "çok", "yok", "pek", "hiç", "hep", "artık", "ancak", "fakat",
        "hem", "daha", "bile", "yine", "gene", "ve", "ama", "çünkü", "da", "de",
    )

    val NAME_SUFFIX = Js.re("^(?:n?[ıiuü]n|[dt][ae]|[dt][ae]n|[dt][ae]ki|y?l[ae]|[dt][ıiuü]r|y?[aeıiuü]|yd[ıiuü]|ym[ıiuü]ş)$")

    private val ACRONYM_SUFFIX =
        Js.re("^(?:l[ae]r(?:[ıiuü]n|[dt][ae]n?|[dt][ae]ki|l[ae]|[aeıiuü])?|n?[ıiuü]n|[dt][ae]n?|[dt][ae]ki|y?l[ae]|y[aeıiuü]|[dt][ıiuü]r)$")

    private val ACRONYM_WORD = Js.re("^([A-ZÇĞİÖŞÜa-zçğıöşü]*[A-ZÇĞİÖŞÜ]{2,})([a-zçğıöşü]{2,})$")

    val HONORIFIC_TITLES: Set<String> = linkedSetOf("bey", "hanım", "paşa", "efendi", "ağa")

    val PLACE_APOSTROPHE_HEADS: Set<String> = linkedSetOf(
        "denizi", "okyanusu", "okyanus", "gölü", "nehri", "ırmağı", "çayı", "deresi",
        "boğazı", "körfezi", "kanalı", "şelalesi", "adası", "yarımadası", "takımadası",
        "dağı", "ovası", "yaylası", "platosu", "vadisi", "kanyonu", "çölü", "ormanı",
        "mağarası", "havzası", "kıtası",
        "mahallesi", "caddesi", "sokağı", "bulvarı", "meydanı",
        "eyaleti", "oblastı", "bölgesi",
        "sarayı", "kalesi", "köprüsü", "kulesi",
        "cumhuriyeti", "devleti", "imparatorluğu", "krallığı", "prensliği",
    )

    val PLACE_P3SG_SUFFIX = Js.re("^(?:n[ıiuü]n|nd[ae]n?|nd[ae]ki|n[aeıiuü]|yl[ae]|[dt][ıiuü]r|yd[ıiuü]|ym[ıiuü]ş)$")

    private val VOWEL_FINAL = Js.re("[aeıioöuüâîû]$")
    private val N_OR_Y_START = Js.re("^(?:n[ıiuü]n|y)")

    fun isPlaceApostropheHead(stem: String, prevWord: String? = null): Boolean =
        stem in PLACE_APOSTROPHE_HEADS || (stem == "birliği" && prevWord == "avrupa")

    fun isValidPlaceApostrophe(stem: String, suffix: String): Boolean {
        val vowelFinal = VOWEL_FINAL.containsMatchIn(stem)
        if (vowelFinal) {
            if (!PLACE_P3SG_SUFFIX.containsMatchIn(suffix)) return false
        } else {
            if (!NAME_SUFFIX.containsMatchIn(suffix)) return false
            if (N_OR_Y_START.containsMatchIn(suffix)) return false
            if (suffix.startsWith("d") && isVoicelessFinal(stem)) return false
            if (suffix.startsWith("t") && !isVoicelessFinal(stem)) return false
        }
        val firstVowel = suffix.firstOrNull { "aeıioöuü".indexOf(it) >= 0 }
        if (firstVowel != null && !followsHarmony(stem, firstVowel.toString())) return false
        return true
    }

    class CompoundVerbJoinRule(val auxStem: String, val prefix: String, val strictZeroPair: Boolean = false)

    val COMPOUND_VERB_JOINS: Map<String, List<CompoundVerbJoinRule>> = linkedMapOf(
        "vaz" to listOf(CompoundVerbJoinRule("geç", "vaz")),
        "baş" to listOf(CompoundVerbJoinRule("vur", "baş", true)),
        "var" to listOf(CompoundVerbJoinRule("say", "var", true)),
        "ön" to listOf(CompoundVerbJoinRule("gör", "ön", true)),
        "alı" to listOf(CompoundVerbJoinRule("koy", "alı")),
        "devir" to listOf(CompoundVerbJoinRule("al", "devr"), CompoundVerbJoinRule("et", "devr")),
        "af" to listOf(CompoundVerbJoinRule("et", "aff")),
        "his" to listOf(CompoundVerbJoinRule("et", "hiss")),
        "red" to listOf(CompoundVerbJoinRule("et", "redd")),
        "ret" to listOf(CompoundVerbJoinRule("et", "redd")),
        "hal" to listOf(CompoundVerbJoinRule("et", "hall")),
        "zan" to listOf(CompoundVerbJoinRule("et", "zann")),
        "kayıp" to listOf(CompoundVerbJoinRule("et", "kayb"), CompoundVerbJoinRule("ol", "kayb")),
        "kayıt" to listOf(CompoundVerbJoinRule("et", "kayd"), CompoundVerbJoinRule("ol", "kayd")),
        "seyir" to listOf(CompoundVerbJoinRule("et", "seyr")),
        "emir" to listOf(CompoundVerbJoinRule("et", "emr")),
        "hapis" to listOf(CompoundVerbJoinRule("et", "haps")),
        "nakil" to listOf(CompoundVerbJoinRule("et", "nakl")),
        "keşif" to listOf(CompoundVerbJoinRule("et", "keşf")),
        "sabır" to listOf(CompoundVerbJoinRule("et", "sabr")),
        "şükür" to listOf(CompoundVerbJoinRule("et", "şükr")),
        "bahis" to listOf(CompoundVerbJoinRule("et", "bahs")),
        "fetih" to listOf(CompoundVerbJoinRule("et", "feth")),
        "mahv" to listOf(CompoundVerbJoinRule("et", "mahv"), CompoundVerbJoinRule("ol", "mahv")),
        "vaat" to listOf(CompoundVerbJoinRule("et", "vad")),
        "def" to listOf(CompoundVerbJoinRule("et", "def")),
        "men" to listOf(CompoundVerbJoinRule("et", "men")),
    )

    val JOINED_ETMEK_STEMS: Set<String> = linkedSetOf(
        "af", "his", "red", "ret", "hal", "zan", "kayıp", "kayıt", "seyir", "emir",
        "hapis", "nakil", "keşif", "devir", "sabır", "şükür", "bahis", "fetih", "mahv", "vaat", "def", "men", "kat",
    )

    val SEPARATE_ETMEK_SHORT: Set<String> = linkedSetOf("hak", "arz", "yok", "söz", "not", "göç", "alt")

    val SEPARATE_ETMEK_BARE_IMPERATIVE: Set<String> = linkedSetOf(
        "fark", "terk", "hak", "park", "devam", "dikkat", "merak", "kabul", "iptal", "kontrol", "takip", "yardım", "rica", "teşekkür",
    )

    val TIME_NAMES_NO_START_APOSTROPHE: Set<String> = linkedSetOf(
        "ocak", "şubat", "mart", "nisan", "mayıs", "haziran",
        "temmuz", "ağustos", "eylül", "ekim", "kasım", "aralık",
        "pazartesi", "salı", "çarşamba", "perşembe", "cuma", "cumartesi", "pazar",
    )

    val MUSIC_NOTES: Set<String> = linkedSetOf("do", "re", "mi", "fa", "sol", "la", "si")
    val MUSIC_AFTER: Set<String> = linkedSetOf(
        "majör", "minör", "major", "minor", "bemol", "diyez",
        "notası", "notasi", "anahtarı", "anahtari",
    )

    private const val BACK = "aıoâuû"
    private const val FRONT = "eiöüî"
    private const val ROUND = "ouöüû"

    private fun isBack(c: Char) = BACK.indexOf(c) >= 0
    private fun isFront(c: Char) = FRONT.indexOf(c) >= 0
    private fun isRound(c: Char) = ROUND.indexOf(c) >= 0
    private fun isBack(s: String) = s.length == 1 && isBack(s[0])
    private fun isFront(s: String) = s.length == 1 && isFront(s[0])

    /** Last vowel of the word as a one-letter string, or null. */
    fun lastVowel(word: String): String? {
        for (index in word.length - 1 downTo 0) {
            val char = word[index]
            if (isBack(char) || isFront(char)) return char.toString()
        }
        return null
    }

    fun followsHarmony(stem: String, vowel: String): Boolean {
        val last = lastVowel(stem) ?: return true
        val back = isBack(last)
        if (vowel == "a" || vowel == "e") return back == (vowel == "a")
        val round = isRound(last[0])
        val want = if (back) (if (round) "u" else "ı") else if (round) "ü" else "i"
        return vowel == want
    }

    fun sameHighVowels(particle: String): Boolean {
        val high = particle.filter { "ıiuü".indexOf(it) >= 0 }
        return high.all { it == high[0] }
    }

    private val VOICELESS_FINAL = Js.re("[fstkçşhp]$")
    fun isVoicelessFinal(word: String): Boolean = VOICELESS_FINAL.containsMatchIn(word)

    private val BLOCK1 = Js.re("[^aeıioöuü](s?[ıiuü])$")
    private val BLOCK2 = Js.re("l[ae]r$")
    private val BLOCK3 = Js.re("[aıouâû][^aeıioöuü]*lar(?:ın(?:dan?|a|ı)?|ıyla|dan?|a|la)$")
    private val BLOCK4 = Js.re("[eiöüî][^aeıioöuü]*ler(?:in(?:den?|e|i)?|iyle|den?|e|le)$")
    private val BLOCK5 = Js.re("[cç][ae]$")
    private val BLOCK6 = Js.re("[cç][ae](?:d[ae]n?|n[ıi]n|y[aeıi]|yl[ae])$")

    fun hasBlockedApostropheStem(stem: String, skipBareCa: Boolean = false, allowPlaceHead: Boolean = false): Boolean {
        if (!allowPlaceHead && BLOCK1.containsMatchIn(stem)) return true
        if (BLOCK2.containsMatchIn(stem)) return true
        if (BLOCK3.containsMatchIn(stem)) return true
        if (BLOCK4.containsMatchIn(stem)) return true
        if (!skipBareCa && stem.length >= 6 && BLOCK5.containsMatchIn(stem)) return true
        if (stem.length >= 8 && BLOCK6.containsMatchIn(stem)) return true
        return false
    }

    private val VOWEL_OR_Y_FINAL = Js.re("[aeıioöuüâîûy]$")
    private val VOWEL_START = Js.re("^[aeıiuü]")
    private val BACKISH_VOWEL_FINAL = Js.re("[aıioöuüâîû]$")
    private val T_OK_FINAL = Js.re("[fstkçşhpcx]$")

    fun isValidGenericApostrophe(stem: String, suffix: String, skipBareCa: Boolean = false): Boolean {
        if (!NAME_SUFFIX.containsMatchIn(suffix)) return false
        if (hasBlockedApostropheStem(stem, skipBareCa)) return false
        if (N_OR_Y_START.containsMatchIn(suffix) && !VOWEL_OR_Y_FINAL.containsMatchIn(stem)) return false
        if (VOWEL_START.containsMatchIn(suffix) && BACKISH_VOWEL_FINAL.containsMatchIn(stem)) return false
        if (suffix.startsWith("d") && isVoicelessFinal(stem)) return false
        if (suffix.startsWith("t") && !T_OK_FINAL.containsMatchIn(stem)) return false
        return true
    }

    class AcronymApostrophe(val prefix: String, val suffix: String, val withMark: String)

    fun matchAcronymApostrophe(typed: String): AcronymApostrophe? {
        val match = ACRONYM_WORD.find(typed) ?: return null
        val prefix = match.groupValues[1]
        val suffix = match.groupValues[2]
        if (prefix.length < 3 || !ACRONYM_SUFFIX.containsMatchIn(suffix)) return null
        return AcronymApostrophe(prefix, suffix, "${lowerTr(prefix)}'$suffix")
    }

    private val M_PARTICLE = Js.re("^m[iıuü]$")

    fun isValidKnownParticleSuffix(baseRight: String, suffix: String): Boolean {
        val space = baseRight.lastIndexOf(' ')
        if (space == -1) return true
        val baseLast = baseRight.substring(space + 1)
        if (baseLast == "de" || baseLast == "da" || baseLast == "ki") return false
        if (M_PARTICLE.containsMatchIn(baseLast)) {
            val combined = baseLast + suffix
            return QUESTION.containsMatchIn(combined) && sameHighVowels(combined)
        }
        return true
    }

    private val CONSONANT_Y_FINAL = Js.re("[^aeıioöuüâîû]y$")

    fun isHarmoniousApostropheMarkChange(
        formStem: String,
        wordSuffix: String,
        formSuffix: String,
        isInverseStem: Boolean = false,
    ): Boolean {
        if (wordSuffix == formSuffix || wordSuffix.length != formSuffix.length) return true
        for (i in formSuffix.indices) {
            val before = wordSuffix[i]
            val after = formSuffix[i]
            if (before == after) continue
            if (!isBack(after) && !isFront(after)) continue
            val suffixVowel = lastVowel(formSuffix.substring(0, i))
            val prev: String?
            var inverse = false
            if (suffixVowel != null) {
                prev = suffixVowel
            } else if (CONSONANT_Y_FINAL.containsMatchIn(formStem)) {
                prev = "i"
            } else {
                prev = lastVowel(formStem)
                inverse = isInverseStem
            }
            if (prev == null) continue
            val back = !inverse && isBack(prev)
            if (after == 'o' || after == 'ö') {
                if (back != (after == 'o')) return false
                continue
            }
            val round = isRound(prev[0])
            val want = if (back) (if (round) 'u' else 'ı') else if (round) 'ü' else 'i'
            if (after != want) return false
        }
        return true
    }

    private val DT_ELER = Js.re("[dt]eler$")
    private val DT_ALAR = Js.re("[dt]alar$")

    fun collapsedDoubledLocative(first: String, second: String): String? {
        if (second == "de" && DT_ELER.containsMatchIn(first) && first.length >= 7) {
            return "${first.substring(0, first.length - 5)}lerde"
        }
        if (second == "da" && DT_ALAR.containsMatchIn(first) && first.length >= 7) {
            return "${first.substring(0, first.length - 5)}larda"
        }
        return null
    }

    private val VALID_APOSTROPHE_BACK_SUFFIX =
        Js.re("^(?:(?:lar)?(?:s?ı)?(?:n?ın|n?[dt]an?|n?[dt]aki|n?a|n?ı|y?la)|y[aı])$")

    fun fixDisharmoniousApostropheSuffix(word: String): String? {
        val quote = word.indexOf('\'')
        if (quote < 2 || quote != word.lastIndexOf('\'')) return null
        val stem = word.substring(0, quote)
        val suffix = word.substring(quote + 1)
        val keepKi = suffix.endsWith("ki")
        val core = if (keepKi) suffix.substring(0, suffix.length - 2) else suffix
        if (!core.contains('a') || !core.contains('i')) return null
        val fixedSuffix = core.replace('i', 'ı') + (if (keepKi) "ki" else "")
        if (fixedSuffix == suffix || !VALID_APOSTROPHE_BACK_SUFFIX.containsMatchIn(fixedSuffix)) return null
        if (!isHarmoniousApostropheMarkChange(stem, suffix, fixedSuffix)) return null
        return "$stem'$fixedSuffix"
    }

    fun harmonizeQuestionParticle(word: String, prevWord: String, isInverseHarmony: Boolean): String? {
        val match = QUESTION.find(word)
        if (match == null || !sameHighVowels(word)) return null
        val last = lastVowel(prevWord) ?: return null
        val round = isRound(last[0])
        val front = isInverseHarmony || isFront(last)
        val want = if (front) (if (round) 'ü' else 'i') else if (round) 'u' else 'ı'
        val current = match.groupValues[1][1]
        if (current == want) return null
        if (!((current == 'i' && want == 'ı') || (current == 'u' && want == 'ü'))) return null
        val target = word.replace(current, want)
        return if (QUESTION.containsMatchIn(target) && sameHighVowels(target)) target else null
    }

    private val OL_START = Js.re("^ol")
    private val OL_DEAD_START = Js.re("^öl")
    private val PARTICIPLE_END = Js.re("(?:[ıiuü]?yor|m[ıiuü]ş|[ae]c[ae]k)$")

    fun isAuxiliaryOl(prevWord: String, word: String, replacement: String): Boolean =
        OL_START.containsMatchIn(word) && OL_DEAD_START.containsMatchIn(replacement) && PARTICIPLE_END.containsMatchIn(prevWord)
}
