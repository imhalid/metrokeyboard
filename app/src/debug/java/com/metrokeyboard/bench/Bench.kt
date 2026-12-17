package com.metrokeyboard.bench

import com.metrokeyboard.engine.Suggester
import com.metrokeyboard.engine.WordDictionary
import com.metrokeyboard.keyboard.FieldKind
import com.metrokeyboard.keyboard.KeyDef
import com.metrokeyboard.keyboard.KeyType
import com.metrokeyboard.keyboard.KeyboardGeometry
import com.metrokeyboard.keyboard.Layouts
import java.util.zip.ZipFile

/** Debug-only: times the typing engine on a device. adb shell CLASSPATH=<apk> app_process / com.metrokeyboard.bench.Bench <apk> */
object Bench {
    @JvmStatic
    fun main(args: Array<String>) {
        val zip = ZipFile(args[0])
        for (lang in listOf("tr", "en")) {
            val t0 = System.nanoTime()
            val d = WordDictionary(lang)
            zip.getInputStream(zip.getEntry("assets/dict/$lang.txt")).use { d.load(it) }
            println("$lang load ${(System.nanoTime() - t0) / 1_000_000} ms, ${d.size} words")
            val bottom = Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), FieldKind.TEXT, "")
            val l = if (lang == "tr") Layouts.qwertyTurkish(bottom) else Layouts.qwertyEnglish(bottom)
            val s = Suggester(d, KeyboardGeometry(l, 1080f, 600f, 10f, 10f))
            for (w in listOf("becuase", "tommorow", "definately", "gunaydin", "keyboard", "a", "th", "gorusuruz")) {
                repeat(3) { s.suggest(w) }
                val a = System.nanoTime()
                repeat(5) { s.suggest(w) }
                println("  word('$w') ${"%.1f".format((System.nanoTime() - a) / 5e6)} ms")
            }
            val word = if (lang == "tr") "gunaydin" else "something"
            repeat(3) { for (i in 1..word.length) s.suggest(word.substring(0, i)) }
            for (i in 1..word.length) {
                val p = word.substring(0, i)
                val a = System.nanoTime()
                repeat(5) { s.suggest(p) }
                println("  suggest('$p') ${"%.1f".format((System.nanoTime() - a) / 5e6)} ms")
            }
        }
    }
}
