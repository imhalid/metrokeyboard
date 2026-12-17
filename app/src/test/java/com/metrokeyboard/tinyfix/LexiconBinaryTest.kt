package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.Lexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Decoder checks of tinyfix-tr src/lexicon-binary.test.ts. The input lexicon was encoded by the TypeScript encoder
 * (tools/make_golden.ts -> fixtures/alx1_test.bin), so this checks the Kotlin decoder against real ALX1 bytes.
 */
class LexiconBinaryTest {
    private val lex = Lexicon.fromBinary(File(TinyfixTestData.fixturesDir, "alx1_test.bin").readBytes())

    private fun near(actual: Double, expected: Double, rel: Double = 0.05) =
        assertTrue("$actual vs $expected", abs(actual - expected) / expected < rel)

    @Test
    fun decodesUnigramsCapitalShareBigramsAndBloomTiers() {
        assertEquals(17, lex.size) // 13 exact + 4 Bloom tail
        assertEquals(4, lex.pairCount)

        // Exact small counts (< 80)
        assertEquals(4.0, lex.count("zeytin"), 0.0)
        assertEquals(17.0, lex.count("şöför"), 0.0)
        assertEquals(79.0, lex.count("a"), 0.0)

        // Quantized large counts (within 5% relative tolerance)
        near(lex.count("ankara"), 50000.0)
        near(lex.count("bir"), 2_500_000.0)
        near(lex.count("ankara'ya"), 4000.0)

        // Capital share (step 0.02)
        assertTrue(abs(lex.capitalShare("ankara") - 0.98) <= 0.02)
        assertTrue(abs(lex.capitalShare("zeytin") - 0.5) <= 0.02)
        assertEquals(0.0, lex.capitalShare("şöför"), 0.0)
        assertEquals(0.0, lex.capitalShare("yokboylekelime"), 0.0)

        // Bigrams (both byFirst and bySecond partitions)
        near(lex.pair("bir", "şey"), 5325.0)
        assertEquals(45.0, lex.pair("hiç", "bir"), 0.0)
        assertEquals(10.0, lex.pair("ev", "de"), 0.0)
        assertEquals(3.0, lex.pair("çok", "de"), 0.0)
        assertEquals(0.0, lex.pair("ev", "şey"), 0.0)
        assertEquals(0.0, lex.pair("bilinmeyen", "de"), 0.0)

        // Bloom tail tiers
        assertEquals(3.0, lex.count("nadirüç"), 0.0)
        assertEquals(3.0, lex.count("üçüncüform"), 0.0)
        assertEquals(2.0, lex.count("nadiriki"), 0.0)
        assertEquals(2.0, lex.count("ikinciform"), 0.0)
        assertEquals(0.0, lex.count("kesinlikleyoktur123"), 0.0)
        assertEquals(0.0, lex.count(""), 0.0)

        // exactCount skips Bloom tail tiers (used for typo target lookups)
        assertEquals(4.0, lex.exactCount("zeytin"), 0.0)
        near(lex.exactCount("ankara'ya"), 4000.0)
        assertEquals(0.0, lex.exactCount("nadirüç"), 0.0)
        assertEquals(0.0, lex.exactCount("nadiriki"), 0.0)

        // Apostrophe forms skip Bloom tail probes (only matched in exact table)
        assertEquals(0.0, lex.count("nadir'üç"), 0.0)
        near(lex.count("ankara'ya"), 4000.0)

        // Non-alphabet characters safely return 0
        assertEquals(0.0, lex.count("hello123"), 0.0)
        assertEquals(0.0, lex.count("test@example"), 0.0)

        // toTsv() round-trip includes exact entries
        val (unigrams, bigrams) = lex.toTsv()
        assertTrue(unigrams.contains("ankara'ya\t"))
        assertTrue(bigrams.contains("ev de\t10"))
        assertTrue(bigrams.contains("hiç bir\t45"))
    }

    @Test
    fun toTsvMatchesTypeScript() {
        val (unigrams, bigrams) = lex.toTsv()
        val expected = File(TinyfixTestData.fixturesDir, "alx1_test.tsv").readText()
        assertEquals(expected, "$unigrams\n\n$bigrams\n")
    }

    @Test
    fun handlesEmptyLexiconAndRejectsCorruptedHeaders() {
        val empty = Lexicon.fromBinary(File(TinyfixTestData.fixturesDir, "alx1_empty.bin").readBytes())
        assertEquals(0, empty.size)
        assertEquals(0, empty.pairCount)
        assertEquals(0.0, empty.count("ev"), 0.0)
        assertEquals(0.0, empty.pair("ev", "de"), 0.0)

        val error = assertThrows(IllegalArgumentException::class.java) { Lexicon.fromBinary(byteArrayOf(0, 1, 2, 3, 4)) }
        assertTrue(error.message!!.contains("ALX1"))
    }
}
