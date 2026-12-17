package com.metrokeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class GestureDecoderTest {

    private fun accuracy(lang: String, words: List<String>, seeds: Int = 4, sloppiness: Float = 0.28f, numberRow: Boolean = false): Triple<Double, Double, List<String>> =
        accuracy(Fixtures.decoder(lang, numberRow), words, seeds, sloppiness)

    private fun accuracy(dec: com.metrokeyboard.engine.GestureDecoder, words: List<String>, seeds: Int = 4, sloppiness: Float = 0.28f): Triple<Double, Double, List<String>> {
        val g = dec.geometry
        var top1 = 0; var top3 = 0; var n = 0
        val misses = ArrayList<String>()
        for (w in words) for (seed in 0 until seeds) {
            val (xs, ys) = Fixtures.trace(g, w, Random(w.hashCode() * 31L + seed), sloppiness)
            val res = dec.decode(xs, ys, xs.size).map { it.word }
            n++
            if (res.firstOrNull() == w) top1++ else misses += "$w -> ${res.take(4)}"
            if (w in res.take(3)) top3++
        }
        return Triple(top1.toDouble() / n, top3.toDouble() / n, misses)
    }

    private val english = listOf(
        "the", "hello", "keyboard", "phone", "windows", "because", "people", "something", "world", "thanks",
        "would", "about", "there", "what", "where", "when", "good", "morning", "tomorrow", "really",
        "love", "time", "work", "home", "great", "little", "think", "know", "want", "right",
        "going", "should", "could", "never", "always", "question", "together", "everything", "beautiful", "family",
        "friend", "money", "school", "water", "happy", "night", "today", "please", "sorry", "minute",
    )
    private val turkish = listOf(
        "merhaba", "günaydın", "teşekkür", "nasılsın", "güzel", "şimdi", "değil", "için", "çok", "bugün",
        "yarın", "arkadaş", "telefon", "klavye", "tamam", "evet", "hayır", "lütfen", "sonra", "gerçekten",
        "biliyorum", "istiyorum", "geliyor", "burada", "orada", "neden", "zaman", "insan", "dünya", "çalışmak",
    )

    @Test fun englishWordFlow() {
        val (t1, t3, misses) = accuracy("en", english)
        println("EN top1=$t1 top3=$t3\n" + misses.joinToString("\n"))
        assertTrue("top1 $t1\n$misses", t1 >= 0.85)
        assertTrue("top3 $t3", t3 >= 0.95)
    }

    @Test fun turkishWordFlow() {
        val (t1, t3, misses) = accuracy("tr", turkish)
        println("TR top1=$t1 top3=$t3\n" + misses.joinToString("\n"))
        assertTrue("top1 $t1\n$misses", t1 >= 0.85)
        assertTrue("top3 $t3", t3 >= 0.95)
    }

    @Test fun wordFlowWithNumberRow() {
        val (en1, en3, enMiss) = accuracy("en", english, numberRow = true)
        val (tr1, tr3, trMiss) = accuracy("tr", turkish, numberRow = true)
        println("number row: EN top1=$en1 top3=$en3, TR top1=$tr1 top3=$tr3")
        assertTrue("EN top1 $en1\n$enMiss", en1 >= 0.85)
        assertTrue("EN top3 $en3", en3 >= 0.95)
        assertTrue("TR top1 $tr1\n$trMiss", tr1 >= 0.85)
        assertTrue("TR top3 $tr3", tr3 >= 0.95)
    }

    @Test fun wordFlowOnSplitKeyboard() {
        // landscape, the halves apart: traces cross the gap on the real key positions
        for (numberRow in listOf(false, true)) {
            val (en1, en3, enMiss) = accuracy(Fixtures.decoder(Fixtures.landscape("en", numberRow)), english)
            val (tr1, tr3, trMiss) = accuracy(Fixtures.decoder(Fixtures.landscape("tr", numberRow)), turkish)
            println("split numberRow=$numberRow: EN top1=$en1 top3=$en3, TR top1=$tr1 top3=$tr3")
            assertTrue("EN top1 $en1\n$enMiss", en1 >= 0.85)
            assertTrue("EN top3 $en3", en3 >= 0.95)
            assertTrue("TR top1 $tr1\n$trMiss", tr1 >= 0.85)
            assertTrue("TR top3 $tr3", tr3 >= 0.95)
        }
    }

    @Test fun splitKeyboardNoWorseThanUnsplitLandscape() {
        // same width and row height, only the gap differs
        for ((lang, words) in listOf("en" to english, "tr" to turkish)) {
            val (s1, _, _) = accuracy(Fixtures.decoder(Fixtures.landscape(lang)), words, seeds = 3, sloppiness = 0.35f)
            val (u1, _, _) = accuracy(Fixtures.decoder(Fixtures.landscape(lang, split = false)), words, seeds = 3, sloppiness = 0.35f)
            println("$lang landscape sloppy: split top1=$s1 unsplit top1=$u1")
            assertTrue("$lang split $s1 vs unsplit $u1", s1 >= u1 - 0.05)
        }
    }

    @Test fun wordsCrossingTheGapDecode() {
        // every one of these alternates between the halves
        val g = Fixtures.landscape("en")
        val dec = Fixtures.decoder(g)
        val words = listOf("the", "they", "this", "with", "time", "gun", "town", "bring", "tuxedo", "help")
        for (w in words) {
            assertTrue(w, w.map { g.keyFor(it)!!.side }.toSet().size == 2)
            val (xs, ys) = Fixtures.trace(g, w, Random(7), sloppiness = 0f)
            assertEquals(w, dec.decode(xs, ys, xs.size).first().word)
        }
    }

    @Test fun digitsAreNeverFlowed() {
        val dec = Fixtures.decoder("en", numberRow = true)
        val g = dec.geometry
        assertTrue(g.letterKeys.none { it.def.output[0].isDigit() })
        // a learned word with a digit in it can't be shape-written through the number row
        val h = com.metrokeyboard.engine.UserHistory().apply { learn("r2d2") }
        val withHistory = com.metrokeyboard.engine.GestureDecoder(dec.dict, g, h)
        val pts = "r2d2".map { c -> g.keyFor(c)!! }
        val xs = pts.flatMap { k -> List(8) { k.centerX } }.toFloatArray()
        val ys = pts.flatMap { k -> List(8) { k.centerY } }.toFloatArray()
        assertTrue(withHistory.decode(xs, ys, xs.size).none { it.word.any(Char::isDigit) })
        // a trace starting on the number row still starts on the nearest letter
        val one = g.keyFor('1')!!
        val p = g.keyFor('p')!!
        val res = dec.decode(floatArrayOf(one.centerX, p.centerX), floatArrayOf(one.centerY, p.centerY), 2)
        assertTrue(res.all { it.word.none(Char::isDigit) })
    }

    @Test fun sloppyEnglishStillMostlyRight() {
        val (t1, t3, _) = accuracy("en", english, seeds = 3, sloppiness = 0.4f)
        println("EN sloppy top1=$t1 top3=$t3")
        assertTrue("top3 $t3", t3 >= 0.85)
    }

    @Test fun exactTraceIsExact() {
        val dec = Fixtures.decoder("en")
        val g = dec.geometry
        for (w in listOf("hello", "the", "quick", "brown", "jumps", "lazy")) {
            val (xs, ys) = Fixtures.trace(g, w, Random(1), sloppiness = 0f)
            assertEquals(w, dec.decode(xs, ys, xs.size).first().word)
        }
    }

    @Test fun tooShortIsNotAGesture() {
        val dec = Fixtures.decoder("en")
        val k = dec.geometry.keyFor('g')!!
        val xs = floatArrayOf(k.centerX, k.centerX + 5f)
        val ys = floatArrayOf(k.centerY, k.centerY + 3f)
        assertTrue(dec.decode(xs, ys, 2).isEmpty())
    }

    @Test fun decodeIsFast() {
        val dec = Fixtures.decoder("en")
        val (xs, ys) = Fixtures.trace(dec.geometry, "something", Random(3))
        dec.decode(xs, ys, xs.size)
        val t0 = System.nanoTime()
        repeat(20) { dec.decode(xs, ys, xs.size) }
        val ms = (System.nanoTime() - t0) / 1e6 / 20
        assertTrue("decode took $ms ms", ms < 60)
    }
}
