package com.metrokeyboard.engine

/**
 * The Turkish speech models (seda-v0.2 by Ahmet Atasoğlu, CC BY-SA 4.0, streaming Zipformer
 * transducers for sherpa-onnx). The tiny model ships in the APK; the others are downloaded from
 * Hugging Face in settings, from pinned revisions, and checked against these sizes and SHA-256s.
 *
 * A pack holds everything one recogniser needs (the language model is in each pack that uses it),
 * so a pack directory is either complete and usable or absent.
 */
data class PackFile(
    /** path in the model repo */
    val repoPath: String,
    /** file name in the pack directory (flat) */
    val name: String,
    val size: Long,
    val sha256: String,
)

data class VoicePack(
    val id: String,
    val title: String,
    val description: String,
    val repo: String,
    val revision: String,
    val files: List<PackFile>,
    /** streaming chunk in 10 ms frames: 32 = 0.64 s, 64 = 1.28 s */
    val chunk: Int,
    /** beam search with the RNN language model ([LM] is one of [files]) */
    val useLm: Boolean,
    val numThreads: Int,
    /** higher is better: the best installed pack is used */
    val rank: Int,
    val bundled: Boolean = false,
) {
    /** directory name under the voice root; a new revision gets a new directory */
    val dirName: String get() = "$id-${revision.take(7)}"
    val totalBytes: Long get() = files.sumOf { it.size }
    fun url(f: PackFile) = "https://huggingface.co/$repo/resolve/$revision/${f.repoPath}"
    fun file(name: String): PackFile = files.first { it.name == name }

    /** silence fed after the last words when listening stops: one chunk plus the encoder's right context */
    val tailPaddingSeconds: Float get() = when (chunk) {
        64 -> 1.5f
        32 -> 0.9f
        16 -> 0.6f
        else -> 0.5f
    }
}

object VoicePacks {
    const val ENCODER = "encoder.int8.onnx"
    const val DECODER = "decoder.onnx"
    const val JOINER = "joiner.int8.onnx"
    const val TOKENS = "tokens.txt"
    const val LM = "rnnlm.int8.onnx"

    /** where the bundled pack lives in the APK's assets */
    const val ASSET_DIR = "voice/seda-v0.2-tiny"

    private const val TINY_REPO = "atasoglu/seda-v0.2-tiny"
    private const val TINY_REV = "4004cc19758ef5ec8f756d066dfd360b4635e90c"
    private const val LARGE_REPO = "atasoglu/seda-v0.2"
    private const val LARGE_REV = "032365c4fbe10411e3ae367b5f2e8eabb0711a82"

    private val tinyAcoustic = listOf(
        PackFile("c32/encoder.int8.onnx", ENCODER, 6_521_405, "af5569420223f28414855becb18a60c61d6fb2406f3fb5e1627356a9a8a8ea72"),
        PackFile("c32/decoder.onnx", DECODER, 785_430, "5e30aa55ec9a83b7ca8fa830cee654b1336d3b67ac32ec4219c260204b7ab7ad"),
        PackFile("c32/joiner.int8.onnx", JOINER, 131_417, "fff218a9176204908377193313caf01496dd673022cb79347deeb0a195ad8633"),
        // the same 500 BPE tokens in both repos
        PackFile("tokens.txt", TOKENS, 5_203, "f6e134fa357558d0c4ab56fbe380323c30e3d50a13fe402a68328d5a13c2236b"),
    )
    private val lm = PackFile("lm/rnnlm.int8.onnx", LM, 17_876_202, "5c398a430e96400235e14cee6b2dfb2b39869ba733035b869d81f51a15289678")

    /** seda-v0.2-tiny (4.5M parameters), 0.64 s chunks, greedy: sedalib's "fast" mode. In the APK. */
    val tiny = VoicePack(
        id = "tiny", title = "built-in model",
        description = "seda-v0.2-tiny, fast",
        repo = TINY_REPO, revision = TINY_REV, files = tinyAcoustic,
        chunk = 32, useLm = false, numThreads = 1, rank = 0, bundled = true,
    )

    /** the tiny model with beam search and the language model */
    val tinyLm = VoicePack(
        id = "tiny-lm", title = "built-in model with language model",
        description = "seda-v0.2-tiny with the language model: fewer mistakes, a little slower",
        repo = TINY_REPO, revision = TINY_REV, files = tinyAcoustic + lm,
        chunk = 32, useLm = true, numThreads = 1, rank = 1,
    )

    /** seda-v0.2 (66M parameters), 1.28 s chunks, beam search + language model: sedalib's "balanced" mode */
    val large = VoicePack(
        id = "large", title = "large model",
        description = "seda-v0.2, balanced: the most accurate, needs a recent phone",
        repo = LARGE_REPO, revision = LARGE_REV,
        files = listOf(
            PackFile("encoder.int8.onnx", ENCODER, 70_478_003, "cae04ec40a7505a30c1cf1388b473023e8c8cc31201a34b6fee483383d675809"),
            PackFile("decoder.onnx", DECODER, 2_093_081, "d108635fa0d598ddfc62dfdbb052ce88b7a6622f1d03e09b02554a26d6872e91"),
            PackFile("joiner.int8.onnx", JOINER, 259_417, "ed933990d058f3d1b8e2263459e87d4153e6eb74b8d4a55f26074065e67a6717"),
            PackFile("tokens.txt", TOKENS, 5_203, "f6e134fa357558d0c4ab56fbe380323c30e3d50a13fe402a68328d5a13c2236b"),
            lm,
        ),
        chunk = 64, useLm = true, numThreads = 2, rank = 2,
    )

    val downloadable = listOf(tinyLm, large)
    val all = listOf(tiny) + downloadable

    /**
     * Language model weight. sedalib uses 0.6 together with LODR (a token bigram subtracted at
     * -0.5), which sherpa-onnx's Kotlin API does not expose; without LODR 0.6 drops words, 0.3 does not.
     */
    const val LM_SCALE = 0.3f
    const val BEAM = 4

    /** the best of the installed packs ([installed] = pack ids), the bundled one when none is */
    fun select(installed: Set<String>): VoicePack =
        downloadable.filter { it.id in installed }.maxByOrNull { it.rank } ?: tiny

    fun byId(id: String): VoicePack? = all.firstOrNull { it.id == id }
}
