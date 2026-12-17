package com.metrokeyboard

import org.junit.Test

/** Not an assertion test: prints what the bar shows for half-typed words (run with -Dprobe=1). */
class StripProbe {
    @Test fun probe() {
        if (System.getProperty("probe") == null && System.getenv("PROBE") == null) return
        val words = mapOf(
            "tr" to listOf("mer", "merh", "nas", "nası", "teş", "teşe", "gün", "güna", "yar", "yarı", "ken", "kend", "çal", "çalı", "bil", "bilg", "söy", "geli", "gidi", "hayı", "tama", "şim", "şimd", "değ", "deği", "sev", "sevg", "arka", "okul", "kitap"),
            "en" to listOf("some", "beau", "tomo", "prob", "thin", "beca", "beli", "diff", "info", "gove", "rest", "yest", "tha", "wou", "abou", "peo", "inte", "comp", "acco", "beh"),
        )
        for ((lang, list) in words) {
            for (w in list) {
                val t = Typist(lang)
                t.type(w)
                println("$lang %-7s -> %s".format(w, t.strip.joinToString(" | ") { (if (it.bold) "*" else "") + it.text }))
            }
        }
    }
}
