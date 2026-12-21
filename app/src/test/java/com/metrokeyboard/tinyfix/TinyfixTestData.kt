package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.Lexicon
import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import java.io.File

/** Shared data for the tinyfix port tests. Unit tests run with the app module as working directory. */
object TinyfixTestData {
    /** what ships in the APK: the sentence-context model */
    val assetsDir = File("src/main/assets/tinyfix")
    /** what the phone downloads (ModelPacks): lexicon.bin, morph.bin, known.tsv, kept in the repo for the tests */
    val modelDir = File("models/tinyfix-tr")
    val goldenDir = File("src/test/resources/tinyfix/golden")
    val fixturesDir = File(goldenDir, "fixtures")
    val dictDir = File(fixturesDir, "dict")

    val DICT_FILES = listOf("master-dictionary.dict", "non-tdk.dict", "informal.dict", "proper.dict")

    val dictTexts: List<String> by lazy { DICT_FILES.map { File(dictDir, it).readText() } }

    var lexiconLoadMs = 0.0
        private set
    var morphLoadMs = 0.0
        private set

    /** lexicon.bin from Hugging Face (memory-mapped like on device). */
    val lexicon: Lexicon by lazy {
        val t = System.nanoTime()
        val lex = Lexicon.fromBinary(TinyfixAssets.mapFile(File(TinyfixTestData.modelDir, "lexicon.bin")))
        lexiconLoadMs = (System.nanoTime() - t) / 1e6
        lex
    }

    /** morph.bin from Hugging Face. */
    val morph: TurkishMorphology by lazy {
        val t = System.nanoTime()
        val m = TurkishMorphology.fromBinary(TinyfixAssets.mapFile(File(TinyfixTestData.modelDir, "morph.bin")))
        morphLoadMs = (System.nanoTime() - t) / 1e6
        m
    }

    /** Zemberek .dict texts (tinyfix-tr data/morph), as morphology.test.ts uses them. */
    val dictMorph: TurkishMorphology by lazy { TurkishMorphology.fromDictionaries(dictTexts) }

    fun wordList(name: String): List<String> =
        File(dictDir, name).readLines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Undoes make_golden.ts esc(): \\ \t \n \r. */
    fun unescape(s: String): String {
        if (s.indexOf('\\') < 0) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** Golden TSV rows (comment lines starting with '#' dropped), fields unescaped. */
    fun goldenRows(name: String): List<List<String>> =
        File(goldenDir, name).readLines().filter { it.isNotEmpty() && !it.startsWith("#") }.map { line -> line.split("\t").map(::unescape) }

    /** '#key\tvalue' header lines of a golden file. */
    fun goldenHeader(name: String): Map<String, String> =
        File(goldenDir, name).readLines().filter { it.startsWith("#") && it.contains('\t') }
            .associate { it.substring(1).substringBefore('\t') to it.substringAfter('\t') }
}
