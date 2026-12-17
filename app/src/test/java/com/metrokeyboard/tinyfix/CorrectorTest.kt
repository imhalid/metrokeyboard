package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.CandidateKind
import com.metrokeyboard.engine.tinyfix.CorrectOptions
import com.metrokeyboard.engine.tinyfix.Corrector
import com.metrokeyboard.engine.tinyfix.KnownMisspellings
import com.metrokeyboard.engine.tinyfix.Lexicon
import com.metrokeyboard.engine.tinyfix.Settings
import com.metrokeyboard.engine.tinyfix.Turkish
import com.metrokeyboard.engine.tinyfix.WordValidator
import com.metrokeyboard.engine.tinyfix.morphology.MorphAnalysis
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of tinyfix-tr src/corrector.test.ts (sync parts). The lexicon-dependent fixes/keeps/contraction/autoMarked/
 * sentenceCase cases use the data/work TSV lexicon in TypeScript (not shipped); here they run on the shipped lexicon.bin and are
 * re-baselined through tools/make_golden_corrector_tests.ts (p2_corrector_cases.tsv: TypeScript output on the same
 * data). The context-model and inspect-flag tests are in ContextPassTest.
 */
class CorrectorTest {
    private fun settingsFor(tag: String): Settings = when (tag) {
        "contractions" -> Settings.CAREFUL.copy(contractions = true)
        "sentence" -> Settings.CAREFUL.copy(sentenceCase = true)
        else -> Settings.CAREFUL
    }

    @Test
    fun turkishCasing() {
        assertEquals("istanbul ılık", Turkish.lowerTr("İSTANBUL ILIK"))
        assertEquals("Çok", Turkish.matchCase("Cok", "çok"))
        assertEquals("İSTANBUL", Turkish.matchCase("ISTANBUL", "istanbul"))
        assertTrue(Turkish.markVariants("cok").contains("çok"))
    }

    @Test
    fun correctorTestCasesOnShippedData() {
        val correctors = HashMap<String, Corrector>()
        val failures = ArrayList<String>()
        var rows = 0
        var wantDiffers = 0
        for (r in TinyfixTestData.goldenRows("p2_corrector_cases.tsv")) {
            rows++
            val (tag, marked, input, want, ts) = r
            val corrector = correctors.getOrPut(tag) {
                Corrector(TinyfixTestData.lexicon, settingsFor(tag), GoldenP2Test.known, TinyfixTestData.morph)
            }
            val autoMarked = if (marked.isEmpty()) emptyList() else marked.split(",").map { span ->
                span.split("-").let { intArrayOf(it[0].toInt(), it[1].toInt()) }
            }
            val got = corrector.correct(input, CorrectOptions(autoMarked = autoMarked)).text
            if (got != ts) failures.add("[$tag] $input\n    ts=$ts\n    kt=$got")
            if (ts != want) wantDiffers++
            // Idempotence on outputs (corrector.test.ts "fixes (v5)").
            if (tag == "careful" && autoMarked.isEmpty() && got == want) {
                val again = corrector.correct(got).text
                if (again != got) failures.add("[$tag] not idempotent: $got -> $again")
            }
        }
        println("[corrector.test.ts cases] $rows rows, ${rows - failures.size} pass; TypeScript on shipped data differs from the test expectation in $wantDiffers")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun contractionsAreSpelledOutWhenTheOptionIsOn() {
        val corrector = Corrector(TinyfixTestData.lexicon, Settings.CAREFUL.copy(contractions = true), GoldenP2Test.known, TinyfixTestData.morph)
        val fix = corrector.correct("Bugün noldu?").corrections[0]
        assertEquals("ne oldu", fix.replacement)
        assertEquals(CandidateKind.CONTRACTION, fix.kind)
    }

    @Test
    fun turkishRuleHelpers() {
        with(TurkishRules) {
            assertEquals(false, isValidKnownParticleSuffix("kim mi", "ş"))
            assertEquals(false, isValidKnownParticleSuffix("var mı", "ş"))
            assertEquals(true, isValidKnownParticleSuffix("var mı", "sın"))
            assertEquals(true, isValidKnownParticleSuffix("var mı", "ydı"))
            assertEquals(false, isValidKnownParticleSuffix("var mı", "sin"))
            assertEquals(false, isValidKnownParticleSuffix("ya da", "cı"))
            assertEquals(false, isValidKnownParticleSuffix("değil ki", "m"))
            assertEquals(true, isValidKnownParticleSuffix("bir şey", "ler"))

            assertEquals(true, hasBlockedApostropheStem("müslümanlar"))
            assertEquals(true, hasBlockedApostropheStem("japonların"))
            assertEquals(true, hasBlockedApostropheStem("yunanlardan"))
            assertEquals(true, hasBlockedApostropheStem("türklerin"))
            assertEquals(true, hasBlockedApostropheStem("türkçeden"))
            assertEquals(true, hasBlockedApostropheStem("hırvatça"))
            assertEquals(true, hasBlockedApostropheStem("karaca", false))
            assertEquals(false, hasBlockedApostropheStem("karaca", true))
            assertEquals(true, hasBlockedApostropheStem("bakanlığı"))
            assertEquals(false, hasBlockedApostropheStem("zeynep"))
            assertEquals(false, hasBlockedApostropheStem("clara"))
            assertEquals(false, hasBlockedApostropheStem("valerin"))
            assertEquals(true, isValidGenericApostrophe("zeynep", "ten"))
            assertEquals(false, isValidGenericApostrophe("zeynep", "den"))
            assertEquals(false, isValidGenericApostrophe("ankara", "in"))
            assertEquals(true, isValidGenericApostrophe("ankara", "nın"))
            assertEquals(true, isValidGenericApostrophe("google", "ın"))
            assertEquals(false, isValidGenericApostrophe("mark", "ya"))

            fun acr(typed: String) = matchAcronymApostrophe(typed)?.let { listOf(it.prefix, it.suffix, it.withMark) }
            assertEquals(listOf("HEXIM", "den", "hexım'den"), acr("HEXIMden"))
            assertEquals(listOf("KDA", "ların", "kda'ların"), acr("KDAların"))
            assertEquals(listOf("TLS", "nin", "tls'nin"), acr("TLSnin"))
            assertEquals(listOf("MacOS", "daki", "macos'daki"), acr("MacOSdaki"))
            assertEquals(listOf("OpenAI", "den", "openaı'den"), acr("OpenAIden"))
            assertNull(acr("AIde"))
            assertNull(acr("EVde"))
            assertNull(acr("URLs"))

            assertEquals(false, isHarmoniousApostropheMarkChange("mortimer", "i", "ı"))
            assertEquals(true, isHarmoniousApostropheMarkChange("ravenna", "nin", "nın"))
            assertEquals(false, isHarmoniousApostropheMarkChange("mary", "i", "ı"))
            assertEquals(true, isHarmoniousApostropheMarkChange("altay", "in", "ın"))
            assertEquals(true, isHarmoniousApostropheMarkChange("begüm", "un", "ün"))
            assertEquals(true, isHarmoniousApostropheMarkChange("alkol", "un", "ün", true))
            assertEquals(false, isHarmoniousApostropheMarkChange("istanbul", "u", "ü", false))
            assertEquals("ukrayna'sında", fixDisharmoniousApostropheSuffix("ukrayna'sinda"))
            assertEquals("ankara'sındaki", fixDisharmoniousApostropheSuffix("ankara'sindaki"))
            assertEquals("kda'ların", fixDisharmoniousApostropheSuffix("kda'larin"))
            assertNull(fixDisharmoniousApostropheSuffix("ankara'daki"))
            assertNull(fixDisharmoniousApostropheSuffix("ukrayna'sında"))
            assertNull(fixDisharmoniousApostropheSuffix("mortimer'sinda"))

            assertEquals("bölgelerde", collapsedDoubledLocative("bölgedeler", "de"))
            assertEquals("alanlarda", collapsedDoubledLocative("alandalar", "da"))
            assertNull(collapsedDoubledLocative("bölgelerde", "de"))

            assertEquals("mı", harmonizeQuestionParticle("mi", "var", false))
            assertEquals("mısın", harmonizeQuestionParticle("misin", "hazır", false))
            assertEquals("mü", harmonizeQuestionParticle("mu", "gördü", false))
            assertNull(harmonizeQuestionParticle("mi", "saat", true))
            assertEquals("mü", harmonizeQuestionParticle("mu", "alkol", true))
            assertNull(harmonizeQuestionParticle("mü", "oldu", false))

            assertEquals(true, isPlaceApostropheHead("denizi"))
            assertEquals(true, isPlaceApostropheHead("cumhuriyeti"))
            assertEquals(true, isPlaceApostropheHead("mahallesi"))
            assertEquals(true, isPlaceApostropheHead("birliği", "avrupa"))
            assertEquals(false, isPlaceApostropheHead("birliği", "psikiyatri"))
            assertEquals(false, isPlaceApostropheHead("üniversitesi"))
            assertEquals(false, isPlaceApostropheHead("partisi"))
            assertEquals(false, isPlaceApostropheHead("kurumu"))
            assertEquals(true, isValidPlaceApostrophe("denizi", "nin"))
            assertEquals(true, isValidPlaceApostrophe("mahallesi", "nde"))
            assertEquals(true, isValidPlaceApostrophe("cumhuriyeti", "nden"))
            assertEquals(true, isValidPlaceApostrophe("okyanus", "ta"))
            assertEquals(false, isValidPlaceApostrophe("okyanus", "da"))
            assertEquals(false, isValidPlaceApostrophe("denizi", "nın"))
            assertEquals(true, hasBlockedApostropheStem("denizi", true, false))
            assertEquals(false, hasBlockedApostropheStem("denizi", true, true))
        }
    }

    @Test
    fun syntheticRegressionTests() {
        val unigrams = listOf(
            "ortaokul\t1550\t10", "ortaokulda\t160\t0", "orta\t5000\t100", "okul\t4000\t50", "gözlemci\t500\t20",
            "gözlemciden\t100\t0", "her\t50000\t500", "neyse\t5000\t50", "herneyse\t3792\t0", "ikinizin\t500\t5",
            "ikinizinde\t52\t0", "boyunu\t300\t0", "boyunda\t2000\t0", "giyside\t7\t0", "giysi\t1500\t10",
            "kitap\t5000\t50", "kitapta\t2000\t0", "hayal\t4000\t20", "hayalde\t120\t0", "çok\t80000\t500",
            "çokta\t80\t0", "yazım\t1182\t91", "yazımı\t794\t36", "yazılı\t5480\t108", "weeknd\t150\t130",
            "weeknd'in\t70\t65", "müslümanlar\t2000\t1800", "müslümanlara\t665\t500", "japon\t8000\t7000",
            "japonların\t400\t360", "yunan\t22000\t17000", "yunanlardan\t150\t130", "mortimer'ı\t12\t12",
            "ravenna'nın\t12\t12", "bağrım\t8\t0", "alveol\t25\t0", "yüklemek\t300\t0", "bre\t400\t30",
            "bölgelerde\t4800\t50", "bölgedeler\t2\t0", "elif\t500\t270", "elif'in\t120\t100", "elifin\t80\t3",
            "bursa\t5000\t3500", "bursa'dan\t500\t450", "ekim\t60000\t54000", "ekim'de\t800\t750", "ekimde\t300\t30",
            "cabası\t8\t0", "çabası\t804\t25", "asil\t1479\t187", "aşil'in\t53\t40", "suikastçı\t152\t0",
            "suikastçi\t84\t0", "var\t50000\t500", "mi\t10000\t10", "mı\t20000\t10", "saat\t10000\t200",
            "gordu\t0\t0", "gördü\t9944\t20", "mu\t10000\t10", "mü\t8000\t10", "miş\t159\t0", "mısın\t5000\t0",
            "gün\t40000\t200", "kim\t20000\t100", "gelecekm\t0\t0", "geleceksin\t5000\t0", "gelecek\t30000\t100",
            "katıldı\t8000\t10", "katıldımı\t0\t0", "katılımı\t5000\t10",
        ).joinToString("\n")
        val bigrams = listOf("orta okul\t100", "ortaokul da\t2", "var mı\t5000", "saat mi\t40", "gördü mü\t300").joinToString("\n")
        val knownTsv = listOf("kimmi\tkim mi\t0\t3000\tMINED", "varmı\tvar mı\t0\t5000\tMINED").joinToString("\n")
        val validWords = setOf(
            "ortaokul", "ortaokulda", "her", "neyse", "ikinizin",
            "boyunu", "boyunda", "giyside", "giysi", "kitap", "kitapta",
            "hayal", "hayalde", "hayalden", "çok", "çokta", "yazım", "yazımı", "yazılı", "müslümanlar", "müslümanlara",
            "japon", "japonların", "japonlarının", "yunan", "yunanlardan", "yunanlardandır",
            "cabası", "çabası", "asil", "suikastçı", "yükleyince", "bağrım", "alveol", "alveolüsün",
            "bre", "bölgelerde", "bölgedeler",
            "var", "varde", "varda", "vardan", "saat", "saatte", "saatten", "gördü", "günde", "kimmiş",
            "katıldı", "katılımı", "gelecek", "geleceksin",
        )
        val analysesMap = mapOf(
            "japon" to listOf(MorphAnalysis("japon", "Noun", listOf("A3sg"))),
            "japonların" to listOf(MorphAnalysis("japon", "Noun", listOf("A3pl", "Gen"))),
            "yunan" to listOf(MorphAnalysis("yunan", "Noun", listOf("A3sg"))),
            "yunanlardan" to listOf(MorphAnalysis("yunan", "Noun", listOf("A3pl", "Abl"))),
            "yükleyince" to listOf(MorphAnalysis("yükle", "Verb", listOf("When"))),
            "alveolüsün" to listOf(MorphAnalysis("alveol", "Noun", listOf("A3sg", "P3sg", "Zero", "Pres", "A2sg"))),
        )
        val morph = object : WordValidator {
            override fun isWord(form: String) = form in validWords
            override fun analyze(form: String): List<MorphAnalysis> = analysesMap[form] ?: emptyList()
        }
        val c = Corrector(Lexicon.fromTsv(unigrams, bigrams, 1.0, 1.0), Settings.CAREFUL, KnownMisspellings.fromTsv(knownTsv), morph)
        val cases = listOf(
            "Kimmiş?" to "Kimmiş?",
            "Varmısın?" to "Var mısın?",
            "Çocuk ortaokul da okudu." to "Çocuk ortaokulda okudu.",
            "Bu Gözlemci Den geldi." to "Bu Gözlemci Den geldi.",
            "Her neyse tamam." to "Her neyse tamam.",
            "İkinizin de gelmesi gerek." to "İkinizin de gelmesi gerek.",
            "Küçük boyunuda aldım." to "Küçük boyunu da aldım.",
            "Giyside leke vardı." to "Giyside leke vardı.",
            "Bu kitapda yazılı." to "Bu kitapta yazılı.",
            "Bu hayalda güzel." to "Bu hayalda güzel.",
            "Bu çok ta güzel." to "Bu çok ta güzel.",
            "Güzel yazımmı bu." to "Güzel yazım mı bu.",
            "Dün Weekndin şarkısı çaldı." to "Dün Weeknd'in şarkısı çaldı.",
            "Burada Muslumanlara yardım edildi." to "Burada Müslümanlara yardım edildi.",
            "Dönemin Japonlarının ve eski Yunanlardandır." to "Dönemin Japonlarının ve eski Yunanlardandır.",
            "Dün Elifin kitabı geldi." to "Dün Elif'in kitabı geldi.",
            "Bursadan geldik." to "Bursa'dan geldik.",
            "Ekimde soğuk olur." to "Ekimde soğuk olur.",
            "Bu 6 Ekimde oldu." to "Bu 6 Ekim'de oldu.",
            "13 Ekimde oldu." to "13 Ekim'de oldu.",
            "1. Ekimde oldu." to "1. Ekimde oldu.",
            "Veri HEXIMden ve KDAların içinden geldi." to "Veri HEXIM'den ve KDA'ların içinden geldi.",
            "Güncelleme MacOSdaki sorunu çözdü." to "Güncelleme MacOS'daki sorunu çözdü.",
            "GÜNde iki kez." to "GÜNde iki kez.",
            "Bu işin cabası şudur." to "Bu işin cabası şudur.",
            "Dün Asil'in ödevi bitti." to "Dün Asil'in ödevi bitti.",
            "Yazar Mortimer'i anlattı." to "Yazar Mortimer'i anlattı.",
            "Eski Ravenna'nin duvarları." to "Eski Ravenna'nın duvarları.",
            "Prens Morza Bagrim burada kaldı." to "Prens Morza Bagrim burada kaldı.",
            "Bu alveolusun yapısı." to "Bu alveolusun yapısı.",
            "Bir suikastci yakalandı." to "Bir suikastçı yakalandı.",
            "Tekrar yukleyince düzeldi." to "Tekrar yükleyince düzeldi.",
            "Ukrayna'sinda yaşananlar." to "Ukrayna'sında yaşananlar.",
            "var mi?" to "var mı?",
            "gordu mu?" to "gördü mü?",
            "saat mi?" to "saat mi?",
            "Bu breki kazandı." to "Bu breki kazandı.",
            "Başka bölgedelerde görüldü." to "Başka bölgedelerde görüldü.",
            "Bu bölgelerdede görüldü." to "Bu bölgelerde de görüldü.",
            "Toplantıya katıldımı?" to "Toplantıya katıldı mı?",
        )
        for ((input, want) in cases) assertEquals(input, want, c.correct(input).text)
        for (sample in listOf("Küçük boyunuda aldım.", "Dün Weekndin şarkısı çaldı.", "Bursadan geldik.", "Veri HEXIMden geldi.", "gordu mu?")) {
            val once = c.correct(sample).text
            assertEquals(once, c.correct(once).text)
        }
    }
}
