package com.metrokeyboard.engine.tinyfixen

/**
 * The plain rules of English tinyfix: contractions typed without the apostrophe, British spellings that are not
 * misspellings, newer everyday words the word list lacks, which words are checked at all.
 * Port of tinyfix's src/engine/rules.ts (Caleb Fahlgren, MIT).
 */
object Rules {
    private val CONTRACTIONS = mapOf(
        "arent" to "aren't", "cant" to "can't", "couldnt" to "couldn't", "didnt" to "didn't", "doesnt" to "doesn't",
        "dont" to "don't", "hadnt" to "hadn't", "hasnt" to "hasn't", "havent" to "haven't", "im" to "I'm",
        "isnt" to "isn't", "ive" to "I've", "shouldnt" to "shouldn't", "thats" to "that's", "theres" to "there's",
        "theyre" to "they're", "theyve" to "they've", "wasnt" to "wasn't", "werent" to "weren't", "weve" to "we've",
        "whats" to "what's", "wont" to "won't", "wouldnt" to "wouldn't", "youre" to "you're", "youve" to "you've",
    )

    private val BRITISH_OUR_ENDING = Regex("(.{2,})our(s|ed|ing|ite|ites|ful|able|ably|less|hood|hoods|ly|ist|ists|er|ers)?$")
    private val BRITISH_ISE_ENDING = Regex("(is|ys)(e|es|ed|ing|er|ers|ation|ations|able)$")
    private val BRITISH_DOUBLED_L = Regex(
        "^(un|re|mis|pre)?(travel|cancel|model|label|signal|fuel|level|total|marvel|counsel|jewel|tunnel|channel|shovel|dial|equal|quarrel|rival|panel|funnel|pencil|spiral|trial)l(ed|ing|er|ers|or|ors)$",
    )
    private const val MIN_LENGTH_FOR_ISE_RULE = 7
    /** "councillor", "panellist", "pedalling": a doubled l before an ending where American English has one */
    private val BRITISH_DOUBLED_L_ENDING = Regex("ll(ed|ing|er|ers|or|ors|ist|ists|ous)$")
    /** "epicentre", "kilometres", "centred": re where American English has er */
    private val BRITISH_RE_ENDING = Regex("([^aeiou])re(s|d)?$")
    private const val MIN_LENGTH_FOR_RE_RULE = 5
    /** "paediatric", "haemorrhage", "oesophagus": ae and oe where American English has e */
    private val BRITISH_DIGRAPH = Regex("(ae|oe)")
    private const val MIN_LENGTH_FOR_DIGRAPH_RULE = 7

    private fun withPlurals(words: String): Set<String> = words.split(" ").flatMap { listOf(it, it + "s") }.toSet()

    private val BRITISH_WORDS = withPlurals(
        "theatre centre centred metre litre fibre calibre sombre spectre defence offence licence pretence catalogue analogue programme judgement " +
            "ageing aluminium fulfil enrol skilful wilful jewellery tyre grey mould moulding plough sceptical sceptic cheque kerb draught manoeuvre " +
            "paediatric anaesthetic foetus oestrogen moustache pyjamas storey acknowledgement instalment distil instil appal " +
            "whisky enquiry amongst whilst",
    )

    /** everyday words newer than the word list, which would otherwise be "corrected" (emoji -> meiji, todo -> too) */
    private val NEWER_WORDS = withPlurals(
        "https emoji todo selfie hashtag livestream chatbot vlog vlogger influencer fintech covid podcaster blogger unfollow " +
            "unfriend retweet screenshare webinar onboarding offboarding skincare smartwatch earbud airpod wifi bluetooth " +
            "async runtime frontend backend dataset username login logout signup checkout touchscreen spreadsheet " +
            "workflow timeline toolbar dropdown popup tooltip codebase repo config dev devops cybersecurity crypto " +
            "kombucha matcha ramen udon pho bao boba poke quinoa kale hummus falafel tahini sriracha kimchi gochujang " +
            "tofu tempeh seitan acai chia granola brunch latte cappuccino espresso macchiato americano frappe smoothie " +
            "barista crema robusta arabica croissant focaccia ciabatta brioche sourdough gelato prosecco charcuterie " +
            "hygge wellness mindfulness hangry yeet meme binge rewatch preorder crowdfund carpool rideshare " +
            "staycation glamping bae vibe vibes ghosting doomscroll doomscrolling cringe adulting",
    )

    fun isNewerWord(lower: String) = lower in NEWER_WORDS

    /** British spellings, so "colour" isn't treated as a misspelling of "color" */
    fun isBritishSpelling(lower: String, isKnown: (String) -> Boolean): Boolean {
        if (lower in BRITISH_WORDS) return true
        if (BRITISH_DOUBLED_L.containsMatchIn(lower)) return true
        val withOr = lower.replace(BRITISH_OUR_ENDING) { m -> m.groupValues[1] + "or" + m.groupValues[2] }
        if (withOr != lower && isKnown(withOr)) return true
        val singleL = lower.replace(BRITISH_DOUBLED_L_ENDING) { m -> "l" + m.groupValues[1] }
        if (singleL != lower && isKnown(singleL)) return true
        val withEr = if (lower.length < MIN_LENGTH_FOR_RE_RULE) lower else lower.replace(BRITISH_RE_ENDING) { m ->
            val ending = m.groupValues[2]
            m.groupValues[1] + "er" + (if (ending == "d") "ed" else ending)
        }
        if (withEr != lower && isKnown(withEr)) return true
        if (lower.length >= MIN_LENGTH_FOR_DIGRAPH_RULE && BRITISH_DIGRAPH.containsMatchIn(lower) &&
            isKnown(lower.replaceFirst(BRITISH_DIGRAPH, "e"))) return true
        if (lower.length < MIN_LENGTH_FOR_ISE_RULE) return false
        val withZ = lower.replace(BRITISH_ISE_ENDING) { m -> (if (m.groupValues[1] == "is") "iz" else "yz") + m.groupValues[2] }
        return withZ != lower && isKnown(withZ)
    }

    // JS's $ is the end of the text; Java's would also match before a final line break: \z
    private val SENTENCE_START = Regex("(^|[.!?:\\n]\\s*|^\\s*[-*\u2022]\\s+)\\z")

    fun isSentenceStart(textBefore: String) = SENTENCE_START.containsMatchIn(textBefore)

    private fun isUpper(c: Char) = c.toString() != c.lowercaseChar().toString()

    /** applies the typed casing to a replacement, so "Teh" becomes "The" */
    fun matchCase(typed: String, replacement: String): String =
        if (typed.isNotEmpty() && isUpper(typed[0])) replacement.replaceFirstChar { it.uppercaseChar() } else replacement

    fun applyFixedRule(word: String): String? {
        if (word == "i") return "I"
        val contraction = CONTRACTIONS[word.lowercase()] ?: return null
        return if (contraction.startsWith("I")) contraction else matchCase(word, contraction)
    }

    private val ASCII_WORD = Regex("^[A-Za-z]+$")
    private val NOT_PROSE_TOKEN = Regex("[/@\\\\_#]|\\.\\w")
    private val WHITESPACE = Regex("\\s")

    /** words the engine must leave alone: names, acronyms, identifiers and anything not plainly a word */
    fun isCheckable(word: String, textBefore: String): Boolean {
        if (word.length < 3 || !ASCII_WORD.matches(word)) return false
        if (word == word.uppercase()) return false
        if (word.drop(1).any { it in 'A'..'Z' }) return false
        val capitalized = isUpper(word[0])
        if (capitalized && !isSentenceStart(textBefore)) return false
        val previousToken = textBefore.trimEnd().split(WHITESPACE).lastOrNull().orEmpty()
        return !NOT_PROSE_TOKEN.containsMatchIn(previousToken)
    }
}
