package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.CandidateKind
import com.metrokeyboard.engine.tinyfix.FlagReason
import com.metrokeyboard.engine.tinyfix.context.ContextQuery
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.Correction
import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.FixKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The engine.ts adapter, plus JVM timings and heap footprint (printed; no thresholds asserted). */
class TurkishAutocorrectTest {
    companion object {
        val engine: TurkishAutocorrect by lazy {
            TurkishAutocorrect.load(
                TinyfixAssets.mapFile(File(TinyfixTestData.assetsDir, "lexicon.bin")),
                TinyfixAssets.mapFile(File(TinyfixTestData.assetsDir, "morph.bin")),
                File(TinyfixTestData.assetsDir, "known.tsv").readText(),
            )
        }
    }

    /** pkg/test/inspect.test.ts buildInspectBundle(), encoded by tools/make_inspect_fixture.ts. */
    private fun inspectBundle(contextScorer: ContextScorer? = null): TurkishAutocorrect {
        val dir = TinyfixTestData.fixturesDir
        val autr = TurkishAutocorrect.load(
            TinyfixAssets.mapFile(File(dir, "inspect_lexicon.bin")),
            TinyfixAssets.mapFile(File(dir, "inspect_morph.bin")),
            File(dir, "inspect_known.tsv").readText(),
        )
        autr.contextScorer = contextScorer
        return autr
    }

    /** Scores every candidate by its text (wrapContextModel over a RunModel that looks candidates up). */
    private class FakeScorer(private val scores: Map<String, Double>) : ContextScorer {
        override val supportsNameContext: Boolean get() = false
        override fun score(queries: List<ContextQuery>): List<DoubleArray> =
            queries.map { q -> DoubleArray(q.candidates.size) { scores[q.candidates[it]] ?: 0.0 } }
    }

    /** inspect.test.ts: fixes and flags apart; range / kinds / autoMarked / ignore / code rules. */
    @Test
    fun inspectSeparatesFixesAndFlags() {
        val autr = inspectBundle()
        val text = "Bugün cok herkez hatalarını duzenlemniyor bka Ankara'ya `duzenlemniyor` geldi."
        val res = autr.inspect(text)
        assertEquals(listOf("cok" to "çok", "herkez" to "herkes"), res.fixes.map { it.original to it.replacement })

        // duzenlemniyor (invalid) and bka (rare); Ankara'ya and `duzenlemniyor` in code are not flagged.
        assertEquals(2, res.flags.size)
        val duzen = res.flags.first { it.original == "duzenlemniyor" }
        val bka = res.flags.first { it.original == "bka" }
        assertEquals("duzenlemniyor", text.substring(duzen.from, duzen.to))
        assertEquals(FlagReason.INVALID, duzen.reason)
        assertTrue(duzen.suggestions.toString(), "düzenlemiyor" in duzen.suggestions)
        assertTrue(duzen.suggestions.size <= 5)
        assertEquals("bka", text.substring(bka.from, bka.to))
        assertEquals(FlagReason.RARE, bka.reason)
        assertEquals("bak", bka.suggestions[0])

        val inRange = autr.inspect(text, bka.from, bka.to)
        assertEquals(emptyList<TurkishAutocorrect.Fix>(), inRange.fixes)
        assertEquals(listOf("bka"), inRange.flags.map { it.original })

        val onlyMarks = autr.inspect(text, kinds = setOf(FixKind.TURKCE_KARAKTER))
        assertEquals(listOf("cok"), onlyMarks.fixes.map { it.original })
        assertEquals(emptyList<TurkishAutocorrect.Flag>(), onlyMarks.flags)
        val onlySpelling = autr.inspect(text, kinds = setOf(FixKind.YAZIM))
        assertEquals(listOf("herkez"), onlySpelling.fixes.map { it.original })
        assertEquals(2, onlySpelling.flags.size)

        autr.ignore("DUZENLEMNİYOR")
        assertEquals(listOf("bka"), autr.inspect(text).flags.map { it.original })
        autr.unignore("duzenlemniyor")
        assertEquals(2, autr.inspect(text).flags.size)

        val autoRes = autr.inspect("Bugün cok geldi.", autoMarked = listOf(intArrayOf(0, 5)))
        assertEquals("çok", autoRes.fixes.firstOrNull()?.replacement)
    }

    /** inspect.test.ts: with a context model, inspect() re-ranks suggestions in the sentence. */
    @Test
    fun inspectWithContextReranksSuggestions() {
        val autr = inspectBundle(FakeScorer(mapOf("düzenleniyor" to 1.1, "düzenlemiyor" to -0.1)))
        val text = "Bugün hatalarını duzenlemniyor."
        assertEquals("düzenlemiyor", autr.inspect(text).flags.first { it.original == "duzenlemniyor" }.suggestions[0])
        val flag = autr.inspect(text, context = true).flags.first { it.original == "duzenlemniyor" }
        assertEquals("düzenleniyor", flag.suggestions[0])
    }

    @Test
    fun checkWithRangeKindsAndIgnore() {
        val text = "Bugün cok yorgunum ama yarın Ankaraya gidiyorum"
        val all = engine.check(text)
        assertEquals(listOf("çok", "Ankara'ya"), all.map { it.replacement })
        assertEquals(listOf(FixKind.TURKCE_KARAKTER, FixKind.KESME), all.map { it.kind })
        assertTrue(all.all { it.confidence in 0.0..1.0 && it.scope == TurkishAutocorrect.FixScope.KELIME })
        // Only the word just typed.
        val start = text.indexOf("Ankaraya")
        assertEquals(listOf("Ankara'ya"), engine.check(text, start, start + "Ankaraya".length).map { it.replacement })
        assertEquals(emptyList<TurkishAutocorrect.Fix>(), engine.check(text, 0, 5))
        // Kind filter.
        assertEquals(listOf("çok"), engine.check(text, kinds = setOf(FixKind.TURKCE_KARAKTER)).map { it.replacement })
        // Ignore list (lowerTr-normalized).
        engine.ignore("COK")
        try {
            assertEquals(listOf("Ankara'ya"), engine.check(text).map { it.replacement })
        } finally {
            engine.unignore("cok")
        }
        assertEquals(2, engine.check(text).size)
        // Code spans are left alone.
        assertEquals(emptyList<TurkishAutocorrect.Fix>(), engine.check("`cok` kod"))
        assertEquals("Bugün çok yorgunum ama yarın Ankara'ya gidiyorum", TurkishAutocorrect.applyFixes(text, all))
        // Sentence rules are on by default (engine.ts settingsFor), off when a kind filter leaves "noktalama" out.
        assertEquals("Merhaba. Ben geldim", TurkishAutocorrect.applyFixes("merhaba.ben geldim", engine.check("merhaba.ben geldim")))
    }

    @Test
    fun kindMappingAndConfidence() {
        fun c(kind: CandidateKind, original: String, replacement: String) = Correction(0, original.length, original, replacement, kind, 3.0)
        assertEquals(FixKind.BITISIK_AYRI, TurkishAutocorrect.mapCorrectionKind(c(CandidateKind.KNOWN, "hiç bir", "hiçbir")))
        assertEquals(FixKind.TURKCE_KARAKTER, TurkishAutocorrect.mapCorrectionKind(c(CandidateKind.KNOWN, "sey", "şey")))
        assertEquals(FixKind.YAZIM, TurkishAutocorrect.mapCorrectionKind(c(CandidateKind.KNOWN, "herkez", "herkes")))
        assertEquals(FixKind.BITISIK_AYRI, TurkishAutocorrect.mapCorrectionKind(c(CandidateKind.SPLIT, "birşey", "bir şey")))
        assertEquals(0.818, TurkishAutocorrect.marginToConfidence(3.0), 0.0)
        assertEquals(0.5, TurkishAutocorrect.marginToConfidence(0.0), 0.0)
        assertEquals(1.0, TurkishAutocorrect.marginToConfidence(Double.POSITIVE_INFINITY), 0.0)
    }

    private fun stats(name: String, nanos: LongArray): String {
        nanos.sort()
        val mean = nanos.average() / 1e6
        return String.format("%s: n=%d mean %.3f ms, median %.3f ms, p95 %.3f ms, max %.2f ms", name, nanos.size, mean,
            nanos[nanos.size / 2] / 1e6, nanos[(nanos.size * 95) / 100] / 1e6, nanos.last() / 1e6)
    }

    @Test
    fun timingsAndFootprint() {
        val rt = Runtime.getRuntime()
        fun used(): Long { repeat(3) { System.gc(); Thread.sleep(50) }; return rt.totalMemory() - rt.freeMemory() }
        val before = used()
        val t0 = System.nanoTime()
        val fresh = TurkishAutocorrect.load(
            TinyfixAssets.mapFile(File(TinyfixTestData.assetsDir, "lexicon.bin")),
            TinyfixAssets.mapFile(File(TinyfixTestData.assetsDir, "morph.bin")),
            File(TinyfixTestData.assetsDir, "known.tsv").readText(),
        )
        val loadMs = (System.nanoTime() - t0) / 1e6
        val after = used()
        println(String.format("[tinyfix load] %.1f ms (lexicon mmap + known.tsv + morph.bin), heap after load +%.1f MB (lexicon.bin and morph.bin are memory-mapped, not on the heap)",
            loadMs, (after - before) / 1e6))

        // Keyboard windows: sentence start -> current word (≤ 10 words), range = last word; and whole sentences.
        val sentences = GoldenP2Test.readGolden("p2_correct.tsv").map { it.input }.filter { it.isNotBlank() }
        val windows = ArrayList<Triple<String, Int, Int>>()
        val word = Regex("\\S+")
        for (s in sentences) {
            val words = word.findAll(s).toList()
            val last = words.getOrNull(minOf(words.size, 10) - 1) ?: continue
            windows.add(Triple(s.substring(0, last.range.last + 1), last.range.first, last.range.last + 1))
        }
        for (w in windows.take(2000)) fresh.check(w.first, w.second, w.third) // JIT warm-up
        for (s in sentences.take(1000)) fresh.check(s)
        val windowNs = LongArray(windows.size)
        windows.forEachIndexed { i, w -> val t = System.nanoTime(); fresh.check(w.first, w.second, w.third); windowNs[i] = System.nanoTime() - t }
        val sentenceNs = LongArray(sentences.size)
        sentences.forEachIndexed { i, s -> val t = System.nanoTime(); fresh.check(s); sentenceNs[i] = System.nanoTime() - t }
        val noPunct = FixKind.entries.filter { it != FixKind.NOKTALAMA && it != FixKind.KISALTMA }.toSet()
        val windowNoSentNs = LongArray(windows.size)
        windows.forEachIndexed { i, w -> val t = System.nanoTime(); fresh.check(w.first, w.second, w.third, kinds = noPunct); windowNoSentNs[i] = System.nanoTime() - t }
        val avgWords = windows.sumOf { word.findAll(it.first).count() }.toDouble() / windows.size
        println(String.format("[tinyfix timing] windows avg %.1f words", avgWords))
        println("[tinyfix timing] " + stats("check(window, range=last word), sentence rules on", windowNs))
        println("[tinyfix timing] " + stats("check(window, range=last word), sentence rules off", windowNoSentNs))
        println("[tinyfix timing] " + stats("check(full sentence)", sentenceNs))
        println(String.format("[tinyfix footprint] heap after %d checks +%.1f MB over the pre-load baseline (analysis/fuzzy caches warm)",
            windows.size * 2 + sentences.size + 3000, (used() - before) / 1e6))
        fresh.check("son")
    }
}
