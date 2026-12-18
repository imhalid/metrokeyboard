package com.metrokeyboard.engine

/**
 * Finds the one-time code in a text message ("Doğrulama kodunuz: 482913", "Your code is 48-29-13"):
 * a run of 4 to 8 digits (a single space or dash may split it) in a message that says it is a
 * code. With several candidates the one nearest after the word "code" wins. Amounts (followed by
 * TL, ₺, $ …), dates, times and phone numbers are not codes.
 */
object OtpCodes {
    private val KEYWORDS = listOf(
        "kod", "code", "şifre", "sifre", "parola", "otp", "doğrulama", "dogrulama", "onay",
        "verification", "verify", "passcode", "password", "pin", "tek kullanımlık", "tek seferlik",
    )

    /** 4–8 digits, optionally in two or three groups split by one space or dash; not inside a longer number or word */
    private val CANDIDATE = Regex("(?<![\\p{L}\\d.,:/+])(\\d{2,4}(?:[ -]\\d{2,4}){1,2}|\\d{4,8})(?![\\p{L}\\d]|[.,:/]\\d)")
    private val MONEY_AFTER = Regex("^\\s*(tl|try|₺|\\$|usd|eur|€|lira|kr)", RegexOption.IGNORE_CASE)

    fun extract(body: String): String? {
        val lower = body.lowercase(java.util.Locale.forLanguageTag("tr"))
        val keywordAt = KEYWORDS.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }
        if (keywordAt.isEmpty()) return null
        var best: String? = null
        var bestScore = Int.MAX_VALUE
        for (m in CANDIDATE.findAll(body)) {
            val code = m.value.filter { it.isDigit() }
            if (code.length !in 4..8) continue
            if (MONEY_AFTER.containsMatchIn(body.substring(m.range.last + 1))) continue
            // a year in a date ("12.05.2025") or a time ("14:30") is caught by the lookarounds; a lone year isn't a code either
            if (code.length == 4 && m.value.length == 4 && code.toInt() in 1950..2100 && !nearKeyword(m.range.first, keywordAt, 20)) continue
            // nearest after a keyword, then nearest before one
            val score = keywordAt.minOf { k -> if (m.range.first >= k) m.range.first - k else (k - m.range.first) * 3 }
            if (score < bestScore) { bestScore = score; best = code }
        }
        return best
    }

    private fun nearKeyword(at: Int, keywords: List<Int>, within: Int) = keywords.any { kotlin.math.abs(it - at) <= within }
}
