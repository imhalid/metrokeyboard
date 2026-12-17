package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.CorrectOptions
import com.metrokeyboard.engine.tinyfix.Correction
import com.metrokeyboard.engine.tinyfix.Corrector
import com.metrokeyboard.engine.tinyfix.CandidateKind
import com.metrokeyboard.engine.tinyfix.FlagReason
import com.metrokeyboard.engine.tinyfix.KnownMisspellings
import com.metrokeyboard.engine.tinyfix.Lexicon
import com.metrokeyboard.engine.tinyfix.Settings
import com.metrokeyboard.engine.tinyfix.WordContext
import com.metrokeyboard.engine.tinyfix.WordValidator
import com.metrokeyboard.engine.tinyfix.ContextOffsets
import com.metrokeyboard.engine.tinyfix.context.ContextCounts
import com.metrokeyboard.engine.tinyfix.context.ContextFeatures
import com.metrokeyboard.engine.tinyfix.context.ContextKind
import com.metrokeyboard.engine.tinyfix.context.ContextQuery
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.morphology.MorphAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Port of the context-model tests of tinyfix-tr src/corrector.test.ts ("context model v2 features ... contextOffsets",
 * "Context Model v3 ... (override, ambiguous, rescue, priorTypoOriginals)", "inspect(): ... reranks with context"),
 * with correctAsync / inspectAsync as the synchronous correctWithContext / inspectWithContext. The v2 character
 * packer (pack()) is not ported: the shipped model is the v3 subword model.
 */
class ContextPassTest {
    /** A scorer that answers from a function of (query, candidate index); records what it saw. */
    private class FakeScorer(val score: (ContextQuery, Int) -> Double) : ContextScorer {
        override val supportsNameContext: Boolean get() = false
        val seen = ArrayList<ContextQuery>()
        override fun score(queries: List<ContextQuery>): List<DoubleArray> = queries.map { q ->
            seen.add(q)
            DoubleArray(q.candidates.size) { score(q, it) }
        }
    }

    private fun lexCounts(lex: Lexicon) = object : ContextCounts {
        override fun count(form: String) = lex.count(form)
        override fun pair(first: String, second: String) = lex.pair(first, second)
    }

    @Test
    fun featuresAndPerRegimeContextOffsets() {
        val unigrams = listOf(
            "oldu\t5000\t10", "öldü\t2000\t10", "uç\t1000\t5", "üç\t8000\t20", "bende\t10000\t50", "ben\t50000\t200",
            "de\t500000\t1000", "ev\t10000\t100", "evde\t8000\t50", "geldi\t20000\t100", "adam\t5000\t50", "cok\t10\t0",
            "çok\t100000\t500",
        ).joinToString("\n")
        val bigrams = listOf("ben de\t15000", "ev de\t120").joinToString("\n")
        val analysesMap = mapOf(
            "oldu" to listOf(MorphAnalysis("ol", "Verb", listOf("Past", "A3sg"))),
            "öldü" to listOf(MorphAnalysis("öl", "Verb", listOf("Past", "A3sg"))),
            "evde" to listOf(MorphAnalysis("ev", "Noun", listOf("A3sg", "Loc"))),
            "ev" to listOf(MorphAnalysis("ev", "Noun", listOf("A3sg"))),
            "ben" to listOf(MorphAnalysis("ben", "Pron", listOf("A1sg"))),
            "bende" to listOf(MorphAnalysis("ben", "Pron", listOf("A1sg", "Loc"))),
        )
        val morph = object : WordValidator {
            override fun isWord(form: String) = form in analysesMap
            override fun analyze(form: String): List<MorphAnalysis> = analysesMap[form] ?: emptyList()
        }
        val lex = Lexicon.fromTsv(unigrams, bigrams, 1.0, 1.0)
        val isWord = { w: String -> morph.isWord(w) }
        val analyze = { w: String -> morph.analyze(w) }

        assertEquals(1 or 2 or 128, ContextFeatures.morphFeatureBits("oldu", isWord, analyze))
        assertEquals(1 or 4 or 32, ContextFeatures.morphFeatureBits("evde", isWord, analyze))
        assertEquals(1 or 16, ContextFeatures.morphFeatureBits("ben", isWord, analyze))
        assertEquals(0, ContextFeatures.morphFeatureBits("yokboyle", isWord, analyze))

        val feats = ContextFeatures.build(listOf("oldu", "öldü"), ContextKind.MARKS, true, lexCounts(lex), isWord, analyze)
        assertEquals(2, feats.size)
        assertEquals(ContextFeatures.FEATURE_DIM, feats[0].size)
        assertEquals(0.0, feats[0][1], 0.0)
        assertTrue(feats[1][1] < 0)
        assertEquals(0.0, feats[0][3], 0.0)
        assertEquals(0.0, feats[0][4], 0.0)
        assertEquals(1.0, feats[1][4], 0.0)
        assertEquals(1.0, feats[0][5], 0.0)
        assertEquals(1.0, feats[0][6], 0.0)
        assertEquals(1.0, feats[0][10], 0.0)
        assertEquals(1.0, feats[0][11], 0.0)
        assertEquals(1.0, feats[0][17], 0.0)

        // Typed candidate 0, alternative 3.5: clears ASCII (3.0) but not marked (3.0 + 1.0).
        val fake = FakeScorer { _, i -> if (i % 2 == 1) 3.5 else 0.0 }
        val settings = Settings.CAREFUL.copy(
            threshold = Settings.CAREFUL.threshold.copy(context = 3.0),
            contextOffsets = ContextOffsets(0.0, 1.0, 2.5, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
        )
        val c = Corrector(lex, settings, null, morph)
        assertEquals("Adam öldü.", c.correctWithContext("Adam oldu.", fake).text)
        assertEquals("Adam çok oldu.", c.correctWithContext("Adam çok oldu.", fake).text)
        val asciiFlags = fake.seen.flatMap { q -> q.features!!.map { it[5] } }
        assertTrue(1.0 in asciiFlags)
        assertTrue(0.0 in asciiFlags)
    }

    @Test
    fun subwordPackingAndTypoDisambiguation() {
        val vocab = ContextGolden.vocab
        val ids1 = vocab.encode("Ankara'ya giderken GOES-15 verilerini inceledik.")
        assertTrue(ids1.size > 5)
        assertEquals(4, ids1[0])
        assertTrue(5 in ids1)
        assertTrue(6 in ids1)
        assertNotEquals(vocab.encode("içinde").toList(), vocab.encode("için de").toList())
        assertNotEquals(vocab.encode("yıllar").toList(), vocab.encode("yollar").toList())
        assertNotEquals(vocab.encode("oldu").toList(), vocab.encode("öldü").toList())
        val subPacked = ContextFeatures.packSubwords(vocab, listOf(ContextQuery("Ondan hiç ", " alamadım.", listOf("hber", "her", "haber"), null)))
        assertEquals(3, subPacked.n)
        assertEquals(2, subPacked.subwords[0])
        assertEquals(1, subPacked.segments[0])
        assertTrue(2 in subPacked.segments)
        assertTrue(3 in subPacked.segments)

        val unigrams = listOf(
            "ondan\t5000\t100", "hiç\t50000\t200", "her\t100000\t500", "haber\t10000\t100", "alamadım\t2000\t0", "film\t8000\t100",
            "beni\t30000\t100", "çok\t100000\t100", "etkiledi\t1500\t0", "etkili\t11800\t0", "elektrik\t5000\t100",
            "kesintisi\t80\t0", "yüzünden\t8000\t0",
        ).joinToString("\n")
        val validWords = setOf("ondan", "hiç", "her", "haber", "alamadım", "film", "beni", "çok", "etkiledi", "etkili", "elektrik", "kesintisi", "yüzünden")
        val morph = object : WordValidator {
            override fun isWord(form: String) = form in validWords
        }
        val c = Corrector(Lexicon.fromTsv(unigrams, "", 1.0, 1.0), Settings.CAREFUL, null, morph)
        assertEquals("Ondan hiç her alamadım.", c.correct("Ondan hiç hber alamadım.").text)
        assertEquals("Film beni çok etkildi.", c.correct("Film beni çok etkildi.").text)
        assertEquals("Elektrik kesintis yüzünden.", c.correct("Elektrik kesintis yüzünden.").text)
        val hberCands = c.typoCandidatesFor("hber", WordContext(atSentenceStart = false, textHasMarks = true, questionAhead = false))
        assertEquals(listOf("her", "haber"), hberCands.map { it.text })

        // Smoke check: typo queries carry kind=typo in feature slot 18.
        val zero = FakeScorer { _, _ -> 0.0 }
        c.correctWithContext("Ondan hiç hber alamadım.", zero)
        assertTrue(zero.seen.isNotEmpty() && zero.seen.all { q -> q.features!!.all { it[18] == 1.0 } })

        val scoreMap = mutableMapOf(
            "hber" to -2.0, "her" to 1.0, "haber" to 5.5,
            "etkildi" to -2.0, "etkili" to 1.0, "etkiledi" to 4.0,
            "kesintis" to -1.5, "kesintisi" to 4.5,
        )
        val named = FakeScorer { q, i -> scoreMap[q.candidates[i]] ?: 0.0 }
        // Override: switches core's "her" to "haber"; not when the context is not confident enough.
        assertEquals("Ondan hiç haber alamadım.", c.correctWithContext("Ondan hiç hber alamadım.", named).text)
        scoreMap["haber"] = 2.0
        assertEquals("Ondan hiç her alamadım.", c.correctWithContext("Ondan hiç hber alamadım.", named).text)
        scoreMap["haber"] = 5.5
        // Ambiguous: resolves "etkildi" -> "etkiledi".
        assertEquals("Film beni çok etkiledi.", c.correctWithContext("Film beni çok etkildi.", named).text)
        // Rescue: "kesintis" -> "kesintisi" when confident, untouched when weak.
        assertEquals("Elektrik kesintisi yüzünden.", c.correctWithContext("Elektrik kesintis yüzünden.", named).text)
        scoreMap["kesintisi"] = 0.5
        assertEquals("Elektrik kesintis yüzünden.", c.correctWithContext("Elektrik kesintis yüzünden.", named).text)

        // TDK SOMBAHCEMİ words ("Mademki", "illaki") are never split by the context model.
        val kiLex = Lexicon.fromTsv("mademki\t500\t10\nmadem\t500\t10\nillaki\t500\t0\nilla\t500\t0\nki\t50000\t0\n", "", 1.0, 1.0)
        val kiCorrector = Corrector(kiLex, Settings.CAREFUL, null, morph)
        val splitAll = FakeScorer { _, i -> if (i == 0) 0.0 else 10.0 }
        assertEquals("Mademki geldin, illaki konuşalım.", kiCorrector.correctWithContext("Mademki geldin, illaki konuşalım.", splitAll).text)

        // Pause pass: "her" (typed "hber") is re-evaluated in the full sentence -> "haber".
        val pauseText = "Ondan hiç her alamadım."
        val herStart = pauseText.indexOf("her")
        val prior = listOf(Correction(herStart, herStart + 3, "hber", "her", CandidateKind.TYPO, 0.0))
        assertEquals("Ondan hiç haber alamadım.", c.correctWithContext(pauseText, named, CorrectOptions(priorTypoOriginals = prior)).text)

        // Core-restored context: the core "cok" -> "çok" fix is applied in the left context the model sees.
        named.seen.clear()
        c.correctWithContext("Film beni cok etkildi.", named)
        assertTrue(named.seen.map { it.left }.toString(), named.seen.any { it.left.contains("çok") })
    }

    @Test
    fun inspectFlagsOnShippedDataAndContextRerank() {
        val corrector = Corrector(TinyfixTestData.lexicon, Settings.CAREFUL,
            KnownMisspellings.fromTsv(File(TinyfixTestData.assetsDir, "known.tsv").readText()), TinyfixTestData.morph)
        val userSentence = "ben şimdi mesela bir düzenleme yapıyorum ancak bazen metinleri duzenblemiyor yani çok basit kelime harf " +
            "hatalarını duzenlemniyor bka burada mesela."
        val inspected = corrector.inspect(userSentence)
        fun checkResolved(wrong: String, want: String) {
            val fixed = inspected.corrections.firstOrNull { it.original == wrong }
            if (fixed != null) {
                assertEquals(want, fixed.replacement)
                return
            }
            val flagged = inspected.flags.firstOrNull { it.original == wrong }
            assertNotNull("expected \"$wrong\" to be auto-fixed or flagged", flagged)
            assertEquals(flagged!!.suggestions.toString(), want, flagged.suggestions[0])
            assertTrue(flagged.suggestions.size <= 5)
        }
        checkResolved("duzenblemiyor", "düzenlemiyor")
        checkResolved("duzenlemniyor", "düzenlemiyor")
        checkResolved("bka", "bak")

        for (s in listOf(
            "Ankara'ya giderken Ahmet ve Maniwaki hakkında konuştuk.",
            "Maniwaki Kanada'da yer alan küçük bir kasabadır.",
            "TDK ve NATO açıklamaları MacOS ve OpenAI üzerinden paylaşıldı.",
            "Detaylar https://ornek.com/abc adresinde ve test@ornek.com hesabında var.",
            "Yeni özgeçmişimi gönderdim, tripodlar da hazır.",
            "Burda noldu hiç bilmiyorum.",
            "Bazen metinleri düzenlemiyor ama çoğu zaman çalışıyor.",
        )) {
            assertEquals("flags on clean \"$s\"", emptyList<String>(), corrector.inspect(s).flags.map { it.original })
        }
        for ((sent, wrong, want) in listOf(
            Triple("Hoxam bu hafta sonu ders var mı?", "Hoxam", "Hocam"),
            Triple("Tikım bugün çok iyi oynadı.", "Tikım", "Takım"),
            Triple("Otoparkat boş yer kalmamış.", "Otoparkat", "Otoparkta"),
        )) {
            val res = corrector.inspect(sent)
            val fixed = res.corrections.firstOrNull { it.original == wrong }
            val flagged = res.flags.firstOrNull { it.original == wrong }
            assertTrue("expected sentence-start typo \"$wrong\" to be caught", fixed != null || flagged != null)
            assertEquals(want, fixed?.replacement ?: flagged!!.suggestions[0])
        }
        assertEquals(FlagReason.RARE, inspected.flags.firstOrNull { it.original == "bka" }?.reason)
        assertEquals(FlagReason.INVALID, inspected.flags.firstOrNull { it.original == "duzenlemniyor" }?.reason)

        // Context re-ranking of flag suggestions below the auto-fix bar.
        val rerank = FakeScorer { q, i ->
            when (q.candidates[i]) {
                "düzenleniyor" -> 1.1
                "düzenlemiyor" -> -0.1
                else -> 0.0
            }
        }
        val ctxRes = corrector.inspectWithContext("Bazen hatalarını duzenlemniyor ama çalışıyor.", rerank)
        val ctxFlag = ctxRes.flags.firstOrNull { it.original == "duzenlemniyor" }
        assertNotNull("expected duzenlemniyor to stay flagged, fixes=${ctxRes.corrections.map { it.replacement }}", ctxFlag)
        assertEquals("düzenleniyor", ctxFlag!!.suggestions[0])
    }
}
