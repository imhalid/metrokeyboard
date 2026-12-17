package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.morphology.FuzzyCost.turkishEditCost
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Port of tinyfix-tr src/morphology/morphology.test.ts. Uses the Zemberek .dict texts (fromDictionaries) like the
 * TypeScript test. The two binary round-trip tests use
 * AMR1/AMR2 payloads produced by the TypeScript encoder (fixtures/), since the Kotlin port only has the decoder.
 */
class MorphologyTest {
    private val morph = TinyfixTestData.dictMorph

    private fun accepts(words: List<String>, what: String) {
        val rejected = words.filterNot { morph.isWord(it) }
        assertTrue("expected $what to be accepted: $rejected", rejected.isEmpty())
    }

    private fun rejects(words: List<String>, what: String) {
        val accepted = words.filter { morph.isWord(it) }
        assertTrue("expected $what to be rejected: $accepted", accepted.isEmpty())
    }

    @Test
    fun loadsZemberekDictionaries() {
        val t = System.nanoTime()
        TurkishMorphology.fromDictionaries(TinyfixTestData.dictTexts)
        println("[morphology] dictionary load time: ${"%.1f".format((System.nanoTime() - t) / 1e6)} ms")
        assertTrue(morph.isWord("ev"))
    }

    @Test
    fun acceptsAllRequiredValidFormsFromSpecification() = accepts(
        listOf(
            "düşünmüştün", "getirsek", "ekmemi", "yatıyorsun", "olmuştun", "yorumumu", "kitabımı", "öyküsüz",
            "araştırtmaya", "açkılanmayan", "gidecekmişsin", "yapamayacaklarımızdan", "evdekiler", "kitapçılardan",
            "ağzımızı", "burnundan", "diyordum", "yiyeceksin", "soyumdan", "anlaşayım", "göndertme", "getirdiğimi",
            "yapmamı", "olduğumu",
        ),
        "valid word",
    )

    @Test
    fun rejectsAllRequiredInvalidFormsFromSpecification() = rejects(
        listOf(
            "seyehat", "herkez", "yalnış", "yanlız", "malesef", "orjinal", "birşey", "herşey", "geliyom", "gelyorum",
            "yapabiliur", "kazanackasın",
        ),
        "invalid word",
    )

    @Test
    fun rejectsAttachedParticlesConjunctionsColloquialDropsAndBadPhonology() = rejects(
        listOf(
            // Attached question particle (mi/mı/mu/mü)
            "geldinmi", "gidecekmisin", "varmı", "yokmu", "değilmi", "biliyormusun",
            // Attached conjunctions (de/da/ki)
            "olsada", "yinede", "dahada", "nasılda", "öylemi", "iyiki", "demekki", "tabiki",
            // Colloquial vowel-drop contractions
            "burda", "şurda", "orda", "içerde", "dışarda", "yukarda", "ilerde",
            // Phonological / morphotactic violations
            "kitapı", "kitapım", "kitablar", "kitabta", "evte", "evlar", "masaler", "gitecek", "gitiyor",
            "yeyen", "diyer", "evdekiyi", "evdekide",
            // Incomplete modified stems (CannotTerminate)
            "kitab", "ağz", "burn", "hakk", "gid",
        ),
        "invalid form",
    )

    @Test
    fun handlesTurkishPhonology() = accepts(
        listOf(
            // Vowel harmony (including InverseHarmony)
            "evler", "masalar", "gözlerim", "kolumuz", "saatler", "kalpler", "kalbim", "hayallerim",
            // Consonant assimilation
            "kitapta", "kitaptan", "kitapçı", "evde", "evden", "yaptı", "geldi", "seçti", "gitmişti",
            // Consonant voicing & NoVoicing exceptions
            "kitabı", "ağacı", "rengi", "dengi", "çocuğu", "genci", "dermatoloğu", "gidiyor", "ediyor", "hukuku", "holdingi",
            // Vowel drop
            "burnu", "ağzı", "oğlum", "şehrimizde", "aklında", "gönlüm", "ömrümüz", "kıvrıldı", "kavruldu",
            // Consonant doubling
            "hakkı", "hakkımızda", "affına", "tıbbı", "reddi", "zıddı", "hissi",
            // Buffer consonants & compounds
            "arabayı", "arabaya", "arabası", "arabasını", "arabanın", "buzdolabına", "buzdolapları", "buzdolabım", "anaokulunda",
            // Irregulars
            "bana", "sana", "benim", "bizim", "bizlerin", "onunla", "bununla", "neyi", "neye", "neyin", "nesini", "nesine",
            "diyor", "diyorum", "yiyor", "yiyecek", "deyince", "yiyince", "deyip", "yiyip", "suyu", "suyun", "suyumuz", "akarsuyun",
        ),
        "phonologically valid word",
    )

    @Test
    fun handlesNominalInflectionKiCopulaKenAndDerivations() = accepts(
        listOf(
            "ev", "evim", "evin", "evi", "evimiz", "eviniz", "evleri", "evimi", "evine", "evinde", "evinden", "evinin", "evimle", "evce",
            "evdeki", "evdekini", "evdekine", "evdekinde", "evdekinden", "evdekinin", "evdekileri", "evdekilerden", "dünkü",
            "dünküler", "yarınki", "benimki", "benimkini", "masanınki",
            "öğretmenim", "öğretmensin", "öğretmendir", "öğretmendi", "öğretmenmiş", "öğretmense", "evdeyim", "evdeydik",
            "evdeymiş", "evdeyken", "çocukken", "değilim", "değildi", "değilmiş", "değilse", "değildir", "nasılsın", "öyleydi",
            "evli", "evsiz", "insanlık", "güzelliği", "kitapçı", "yavaşça", "insanca", "evcik", "kedicik", "meslektaş",
            "yurttaş", "sınıftaş", "köydeşlerimizden", "odadaş", "tarihsel", "toplumsal", "bilimsel",
        ),
        "valid nominal form",
    )

    @Test
    fun handlesVerbalInflection() = accepts(
        listOf(
            "geliyorum", "geliyorsun", "geliyor", "geliyoruz", "geliyorsunuz", "geliyorlar", "gelmiyorum", "geleceğim",
            "geleceksin", "gelmeyeceğim", "geldim", "geldin", "geldik", "geldiniz", "geldiler", "gelmedim", "gelmişim",
            "gelmişsin", "gelir", "gelirim", "gelmem", "gelmez", "gelmezsin", "gelmeyiz", "gelmeli", "gelmeliyim", "gelse",
            "gelsem", "gelsek", "gelseydim", "geleyim", "gelelim", "gel", "gelsin", "gelin", "geliniz", "gelsinler",
            "gelebilirim", "gelemem", "gelemiyorum", "gelemeyeceğim", "geliyordum", "gelecektim", "gelmiştin", "gelirdi",
            "gelmezdi", "gelmeliydi", "arıyorum", "bekliyor", "okuyorum",
            "gelme", "gelmemi", "gelmek", "gelmekten", "gelmekte", "gelmekle", "gelmekteyim", "geldik", "geldiğim", "gelecek",
            "gelen", "gelenlerden", "gelip", "gelmeyip", "gelerek", "gelmeyerek", "gelince", "gelmeyince", "gelmeden",
            "gelemeden", "geldikten", "yaptıktan", "geldikçe", "gelmedikçe", "gelirken", "geliyorken", "gelecekken",
            "yapıldı", "yapılıyor", "yazılmış", "aranıyor", "alındı", "bilinen", "silindi", "denildi", "yeniyor", "yaptırdı",
            "yaptırttı", "okuttu", "okutturdu", "araştırttı", "bitirdi", "düşürdü", "yıkandı", "giyindi", "tarandı",
            "görüştük", "yazışıyorlar", "tanıştık",
        ),
        "valid verbal form",
    )

    @Test
    fun analyzeReturnsStructuredStemPosAndMorphemes() {
        val samples = listOf(
            Triple("kitabımı", "kitap", "Noun"),
            Triple("gidecekmişsin", "git", "Verb"),
            Triple("araştırtmaya", "araştır", "Verb"),
            Triple("evdekiler", "ev", "Noun"),
            Triple("diyordum", "de", "Verb"),
            Triple("ağzımızı", "ağız", "Noun"),
            Triple("yapamayacaklarımızdan", "yap", "Verb"),
        )
        for ((word, stem, pos) in samples) {
            val analyses = morph.analyze(word)
            assertTrue("expected at least one analysis for \"$word\"", analyses.isNotEmpty())
            val match = analyses.find { it.stem == stem && it.pos == pos }
            assertTrue("expected stem=$stem pos=$pos for \"$word\", got $analyses", match != null)
            assertTrue(match!!.morphemes.isNotEmpty())
        }
        assertEquals(emptyList<Any>(), morph.analyze(""))
        assertEquals(emptyList<Any>(), morph.analyze("seyehat"))
        assertEquals(emptyList<Any>(), morph.analyze("herkez"))
    }

    @Test
    fun handlesCasingCircumflexesEmptyInputAndMiniDictionaries() {
        assertFalse(morph.isWord(""))
        assertTrue(morph.isWord("İSTANBULDA"))
        assertTrue(morph.isWord("GİDECEKMİŞSİN"))
        assertTrue(morph.isWord("IŞIKLARDAN"))
        assertTrue(morph.isWord("hükûmetten"))
        assertTrue(morph.isWord("hükümetten"))
        assertTrue(morph.isWord("âcizane"))
        assertFalse(morph.isWord("kitâbımı"))

        val mini = TurkishMorphology.fromDictionaries(listOf("ev\nkitap\ngelmek [A:Aorist_I]\n"))
        assertTrue(mini.isWord("evdekiler"))
        assertTrue(mini.isWord("kitabımı"))
        assertTrue(mini.isWord("geliyordum"))
        assertFalse(mini.isWord("masa"))
    }

    @Test
    fun sampleWrongAcceptanceRateIsBelow3Percent() {
        val wrong = TinyfixTestData.wordList("sample-wrong.txt")
        assertTrue(wrong.isNotEmpty())
        val accepted = wrong.filter { morph.isWord(it) }
        val rate = accepted.size.toDouble() / wrong.size
        println("[morphology] sample-wrong.txt: ${accepted.size}/${wrong.size} accepted (${"%.2f".format(rate * 100)}%): ${accepted.joinToString(", ")}")
        assertTrue("acceptance ${rate * 100}% must be < 3%: $accepted", rate < 0.03)
    }

    @Test
    fun sampleValidRecallAndLookupSpeed() {
        val valid = TinyfixTestData.wordList("sample-valid.txt")
        val fresh = TurkishMorphology.fromDictionaries(TinyfixTestData.dictTexts)
        var acceptedCount = 0
        var t = System.nanoTime()
        for (w in valid) if (fresh.isWord(w)) acceptedCount++
        val uncachedUs = (System.nanoTime() - t) / 1e3 / valid.size
        t = System.nanoTime()
        for (w in valid) fresh.isWord(w)
        val cachedUs = (System.nanoTime() - t) / 1e3 / valid.size
        println(
            "[morphology] sample-valid.txt: $acceptedCount/${valid.size} accepted (${"%.2f".format(acceptedCount * 100.0 / valid.size)}%) | " +
                "uncached: ${"%.2f".format(uncachedUs)} us/word | cached: ${"%.2f".format(cachedUs)} us/word",
        )
    }

    @Test
    fun binaryAmr1GivesIdenticalIsWordAndAnalyzeToTextDict() {
        // fixtures/amr1_dicts.bin = encodeBinaryDictionary(parseDictionaries(dictTexts)) by the TypeScript encoder.
        val bytes = File(TinyfixTestData.fixturesDir, "amr1_dicts.bin").readBytes()
        val t = System.nanoTime()
        val bin = TurkishMorphology.fromBinary(bytes)
        println("[morphology] binary AMR1 load time: ${"%.1f".format((System.nanoTime() - t) / 1e6)} ms (${bytes.size} bytes raw)")

        val checkWords = TinyfixTestData.wordList("sample-valid.txt") + TinyfixTestData.wordList("sample-wrong.txt") + listOf(
            "hükûmetten", "hükümetten", "âcizane", "kitâbımı", "zeytinyağları", "buzdolabım", "bana", "sana", "diyordum",
            "yiyeceksin", "birbirimize", "çoğumuzdan", "saatler", "kalbim",
        )
        for (word in checkWords) assertEquals("isWord mismatch for \"$word\"", morph.isWord(word), bin.isWord(word))
        for (word in checkWords.take(500)) assertEquals("analyze mismatch for \"$word\"", morph.analyze(word), bin.analyze(word))
        for (word in listOf("hükûmetten", "zeytinyağları", "bana", "diyordum", "ağzımızı", "evdekiler", "kitabımı")) {
            assertEquals("analyze mismatch for \"$word\"", morph.analyze(word), bin.analyze(word))
        }
    }

    @Test
    fun amr2PreservesMorphPriorCountsAndSuffixChainProbabilities() {
        // fixtures/amr2_mini_prior.bin: "düzenlemek\nkullanmak\ngerek\n" + the prior of morphology.test.ts.
        val loaded = TurkishMorphology.fromBinary(File(TinyfixTestData.fixturesDir, "amr2_mini_prior.bin").readBytes())
        assertTrue(loaded.hasPrior)
        assertTrue(loaded.isWord("düzenlemiyor"))
        val pNeg = loaded.priorCount("düzenlemiyor")
        val pPass = loaded.priorCount("düzenleniyor")
        assertTrue("expected ~150 for düzenlemiyor, got $pNeg", pNeg > 100 && pNeg < 220)
        assertTrue("expected active negative ($pNeg) > passive ($pPass)", pNeg > pPass)
        assertTrue(loaded.priorCount("kullandığımda") > 80)
        assertEquals(0.0, loaded.priorCount("duzenblemiyor"), 0.0)

        // Exact values from the TypeScript engine.
        for (line in File(TinyfixTestData.fixturesDir, "amr2_mini_prior.tsv").readLines().filter { it.isNotEmpty() }) {
            val (word, expected) = line.split("\t")
            assertEquals("priorCount($word)", expected.toDouble().toRawBits(), loaded.priorCount(word).toRawBits())
        }
    }

    @Test
    fun fuzzySearchFindsMarkLossOneEditCrossBoundarySwapsAndTwoEditDoubleOmissions() {
        val f1 = morph.fuzzySearch("duzenblemiyor", 1, 20)
        assertTrue(
            "expected düzenlemiyor in fuzzySearch(duzenblemiyor, 1), got: ${f1.joinToString { it.word }}",
            f1.any { it.word == "düzenlemiyor" && it.foldedEdits == 1 },
        )
        // Out-of-band short stems must never leak into results.
        assertTrue("unexpected short candidate in ${f1.joinToString { it.word }}", f1.none { it.word.length < 10 })

        val f2 = morph.fuzzySearch("duzenlemniyor", 1, 20)
        assertTrue(f2.any { it.word == "düzenlemiyor" })
        assertTrue(f2.any { it.word == "düzenleniyor" })

        val fSwap = morph.fuzzySearch("kalelmerimi", 1, 20)
        assertTrue("cross-boundary transposition should be found", fSwap.any { it.word == "kalemlerimi" })

        val fZero = morph.fuzzySearch("kullandğımda", 1, 20)
        assertTrue("zero-count 1-omission should be found", fZero.any { it.word == "kullandığımda" })

        val fDouble1 = morph.fuzzySearch("grkli", 2, 40)
        assertTrue("double omission grkli -> gerekli", fDouble1.any { it.word == "gerekli" })

        val fDouble2 = morph.fuzzySearch("beketiyruz", 2, 40)
        assertTrue("double omission beketiyruz -> bekletiyoruz", fDouble2.any { it.word == "bekletiyoruz" })

        assertTrue(turkishEditCost("duzenblemiyor", "düzenlemiyor") < 1.3)
        assertTrue(turkishEditCost("kullandğımda", "kullandığımda") < 0.7)
    }
}
