package com.metrokeyboard.engine.tinyfix.morphology

import com.metrokeyboard.engine.tinyfix.Js
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.computePhoneticAttributes
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.containsVowel
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.countVowels
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.isVowel
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.isVoicelessStop
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.normalizeCircumflex
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.voiceChar

/**
 * Port of tinyfix-tr src/morphology/dictionary.ts: Zemberek .dict parser, Turkish root attribute inference and
 * stem transition generator. Adapted from Zemberek's TextDictionaryLoader and StemTransitionsBase (Apache 2.0).
 */
object Dictionary {
    private val PRIMARY_POS_MAP: Map<String, String> = mapOf(
        "Noun" to "Noun", "Adj" to "Adj", "Adjective" to "Adj", "Verb" to "Verb", "Pron" to "Pron", "Pronoun" to "Pron",
        "Adv" to "Adv", "Adverb" to "Adv", "Conj" to "Conj", "Conjunction" to "Conj", "Ques" to "Ques", "Question" to "Ques",
        "Postp" to "Postp", "PostPositive" to "Postp", "Det" to "Det", "Determiner" to "Det", "Num" to "Num",
        "Numeral" to "Num", "Dup" to "Dup", "Duplicator" to "Dup", "Interj" to "Interj", "Interjection" to "Interj",
        "Punc" to "Punc", "Punctuation" to "Punc",
    )

    private val SECONDARY_POS_MAP: Map<String, String> = mapOf(
        "Prop" to "ProperNoun", "ProperNoun" to "ProperNoun", "Abbrv" to "Abbreviation", "Abbreviation" to "Abbreviation",
        "Time" to "Time", "Pers" to "PersonalPron", "PersonalPron" to "PersonalPron", "Demons" to "DemonstrativePron",
        "DemonstrativePron" to "DemonstrativePron", "Quant" to "QuantitivePron", "QuantitivePron" to "QuantitivePron",
        "Ques" to "QuestionPron", "QuestionPron" to "QuestionPron", "Reflex" to "ReflexivePron",
        "ReflexivePron" to "ReflexivePron", "Card" to "Card", "Ord" to "Ord", "Dist" to "Dist", "PCDat" to "PCDat",
        "PCAbl" to "PCAbl", "PCNom" to "PCNom", "PCGen" to "PCGen", "PCIns" to "PCIns", "PCAcc" to "PCAcc",
    )

    private val ROOT_ATTR_MAP: Map<String, Int> = mapOf(
        "Voicing" to RA_VOICING, "NoVoicing" to RA_NO_VOICING, "VoicingOpt" to RA_VOICING_OPT,
        "InverseHarmony" to RA_INVERSE_HARMONY, "Doubling" to RA_DOUBLING, "LastVowelDrop" to RA_LAST_VOWEL_DROP,
        "CompoundP3sg" to RA_COMPOUND_P3SG, "CompoundP3sgRoot" to RA_COMPOUND_P3SG_ROOT, "NoSuffix" to RA_NO_SUFFIX,
        "ProgressiveVowelDrop" to RA_PROGRESSIVE_VOWEL_DROP, "Aorist_I" to RA_AORIST_I, "Aorist_A" to RA_AORIST_A,
        "Passive_In" to RA_PASSIVE_IN, "Causative_t" to RA_CAUSATIVE_T, "ImplicitPlural" to RA_IMPLICIT_PLURAL,
        "ImplicitDative" to RA_IMPLICIT_DATIVE, "ImplicitP1sg" to RA_IMPLICIT_P1SG, "ImplicitP2sg" to RA_IMPLICIT_P2SG,
        "FamilyMember" to RA_FAMILY_MEMBER, "Reciprocal" to RA_RECIPROCAL, "NonReciprocal" to RA_NON_RECIPROCAL,
        "Reflexive" to RA_REFLEXIVE, "Dummy" to RA_DUMMY, "NounConsInsert_n" to RA_NOUN_CONS_INSERT_N, "Ext" to RA_EXT,
        "Informal" to RA_INFORMAL,
    )

    /**
     * Known non-TDK entries and typos inside Zemberek's master-dictionary.dict, excluded so the autocorrector does
     * not treat common joined/colloquial misspellings as valid.
     */
    private val EXCLUDED_NON_TDK_LEMMAS = hashSetOf(
        "afedersin", "afedersinin", "ardarda", "birara", "birarada", "çöğunlukla", "elele", "herbiri", "herzaman",
        "ilerde", "keşki", "kolkola", "yanısıra",
    )

    private fun makeKey(rootLemma: String, primaryPos: String, secondaryPos: String): String =
        if (secondaryPos == "None") "${rootLemma}_$primaryPos" else "${rootLemma}_${primaryPos}_$secondaryPos"

    private fun inferAttributes(root: String, primaryPos: String, secondaryPos: String, attrs: Int): Int {
        var out = attrs
        val len = root.length
        if (len == 0) return out
        val last = root[len - 1].toString()
        val prev = if (len > 1) root[len - 2].toString() else ""
        val vowels = countVowels(root)

        if (primaryPos == "Verb") {
            // Special verbs handled separately in StemTransitions / Morphotactics.
            if (root == "de" || root == "ye" || root == "i" || root == "değil") return out

            // Progressive vowel drop: verb stems ending in a vowel (ara -> ar-ıyor, bekle -> bekl-iyor).
            if (isVowel(last)) out = out or RA_PROGRESSIVE_VOWEL_DROP

            // Aorist: default single-syllable -> -Ar, multi-syllable -> -Ir (unless explicitly tagged).
            if ((out and (RA_AORIST_A or RA_AORIST_I)) == 0) {
                out = if (vowels <= 1 && !isVowel(last)) out or RA_AORIST_A else out or RA_AORIST_I
            }

            // Passive: vowel-final or l-final stems take -In/-InIl; others take +nIl.
            if (isVowel(last) || last == "l") out = out or RA_PASSIVE_IN

            // Causative -t: vowel-final stems, or multi-syllable stems ending in r or l.
            if (isVowel(last) || (vowels > 1 && (last == "r" || last == "l"))) out = out or RA_CAUSATIVE_T

            return out
        }

        // Non-verb automatic consonant voicing (kitap -> kitab, ağaç -> ağac, renk -> reng, psikolog -> psikoloğ).
        if ((primaryPos == "Noun" || primaryPos == "Adj" || primaryPos == "Num" || primaryPos == "Pron") &&
            secondaryPos != "ProperNoun" &&
            secondaryPos != "Abbreviation" &&
            (out and (RA_VOICING or RA_NO_VOICING or RA_VOICING_OPT or RA_DOUBLING or RA_INVERSE_HARMONY or RA_NO_SUFFIX or RA_COMPOUND_P3SG)) == 0
        ) {
            val endsWithNk = len >= 2 && prev == "n" && last == "k"
            val endsWithVowelG = len >= 2 && isVowel(prev) && last == "g"
            if (endsWithNk) {
                out = out or RA_VOICING
            } else if (vowels > 1 && (isVoicelessStop(last) || endsWithVowelG)) {
                out = out or RA_VOICING
            }
        }
        return out
    }

    private class PendingRef(val item: DictionaryItem, val refKey: String)

    /**
     * Parses one or more Zemberek `.dict` texts into DictionaryItems. `A:Informal`, `A:Ext` and `P:Punc` entries are
     * skipped to preserve spellchecking precision.
     */
    fun parseDictionaries(texts: List<String>): List<DictionaryItem> {
        val items = ArrayList<DictionaryItem>()
        val byKey = HashMap<String, DictionaryItem>()
        val pendingRefs = ArrayList<PendingRef>()

        for (text in texts) {
            var start = 0
            val n = text.length
            while (start <= n) {
                var end = text.indexOf('\n', start)
                if (end == -1) end = n
                var lineEnd = end
                if (lineEnd > start && text[lineEnd - 1].code == 13) lineEnd--
                val rawLine = Js.trim(text.substring(start, lineEnd))
                start = end + 1

                if (rawLine.isEmpty() || rawLine[0] == '#') continue

                val bracketIdx = rawLine.indexOf('[')
                val rawLemma = Js.trim(if (bracketIdx == -1) rawLine else rawLine.substring(0, bracketIdx))
                if (rawLemma.isEmpty()) continue

                var primaryPos: String? = null
                var secondaryPos = "None"
                var attrs = RA_NONE
                var rawPron = ""
                var rawRoots = ""
                var refSpec = ""
                var index = 0

                if (bracketIdx != -1) {
                    val closeIdx = rawLine.lastIndexOf(']')
                    val meta = if (closeIdx > bracketIdx) rawLine.substring(bracketIdx + 1, closeIdx) else rawLine.substring(bracketIdx + 1)
                    var segStart = 0
                    while (segStart <= meta.length) {
                        var segEnd = meta.indexOf(';', segStart)
                        if (segEnd == -1) segEnd = meta.length
                        val seg = Js.trim(meta.substring(segStart, segEnd))
                        segStart = segEnd + 1
                        if (seg.isEmpty()) continue

                        val colon = seg.indexOf(':')
                        if (colon == -1) continue
                        val tag = Js.trim(seg.substring(0, colon))
                        val value = Js.trim(seg.substring(colon + 1))

                        when (tag) {
                            "P" -> {
                                val comma = value.indexOf(',')
                                if (comma == -1) {
                                    PRIMARY_POS_MAP[value]?.let { primaryPos = it }
                                } else {
                                    val p1 = Js.trim(value.substring(0, comma))
                                    val p2 = Js.trim(value.substring(comma + 1))
                                    PRIMARY_POS_MAP[p1]?.let { primaryPos = it }
                                    SECONDARY_POS_MAP[p2]?.let { secondaryPos = it }
                                }
                            }
                            "A" -> {
                                var aStart = 0
                                while (aStart <= value.length) {
                                    var aEnd = value.indexOf(',', aStart)
                                    if (aEnd == -1) aEnd = value.length
                                    val attrName = Js.trim(value.substring(aStart, aEnd))
                                    aStart = aEnd + 1
                                    if (attrName.isEmpty()) continue
                                    ROOT_ATTR_MAP[attrName]?.let { attrs = attrs or it }
                                }
                            }
                            "Pr", "pr" -> rawPron = value
                            "Roots" -> rawRoots = value
                            "Index" -> {
                                val parsed = Js.parseInt(value)
                                if (!parsed.isNaN()) index = parsed.toInt()
                            }
                            "Ref" -> refSpec = value
                        }
                    }
                }

                // Skip punctuation, informal spellings, and non-TDK [A:Ext] entries.
                if (primaryPos == "Punc" || (attrs and (RA_INFORMAL or RA_EXT)) != 0) continue

                val lowerLemma = lowerTr(rawLemma)
                val normLemma = normalizeCircumflex(lowerLemma)
                if (normLemma in EXCLUDED_NON_TDK_LEMMAS) continue

                // Default POS inference.
                if (primaryPos == null) {
                    if (normLemma.length > 3 && (normLemma.endsWith("mak") || normLemma.endsWith("mek"))) {
                        primaryPos = "Verb"
                    } else {
                        primaryPos = "Noun"
                        val firstRaw = rawLemma.substring(0, 1)
                        if (firstRaw != lowerTr(firstRaw)) secondaryPos = "ProperNoun"
                    }
                }
                val pos: String = primaryPos!!

                val root = if (pos == "Verb" && normLemma.length > 3 && (normLemma.endsWith("mak") || normLemma.endsWith("mek"))) {
                    normLemma.substring(0, normLemma.length - 3)
                } else {
                    normLemma
                }

                val pronunciation = if (rawPron.isNotEmpty()) normalizeCircumflex(lowerTr(rawPron)) else root
                val inferredAttrs = inferAttributes(root, pos, secondaryPos, attrs)
                val key = makeKey(normLemma, pos, secondaryPos)

                val item = DictionaryItem(key, lowerLemma, root, pronunciation, pos, secondaryPos, inferredAttrs, index, null)
                items.add(item)
                val lowerKey = lowerTr(key)
                if (index == 0 && !byKey.containsKey(lowerKey)) byKey[lowerKey] = item
                if (refSpec.isNotEmpty()) pendingRefs.add(PendingRef(item, normalizeCircumflex(lowerTr(refSpec))))

                // Dummy CompoundP3sgRoot stem for compound nouns with Roots:r1-r2
                // (zeytinyağı [A:CompoundP3sg; Roots:zeytin-yağ] -> dummy root "zeytinyağ").
                if ((inferredAttrs and RA_COMPOUND_P3SG) != 0 && rawRoots.isNotEmpty() && pos == "Noun") {
                    val dashIdx = rawRoots.indexOf('-')
                    if (dashIdx > 0 && dashIdx < rawRoots.length - 1) {
                        val compoundRoot = normalizeCircumflex(lowerTr(rawRoots.substring(0, dashIdx) + rawRoots.substring(dashIdx + 1)))
                        if (compoundRoot.isNotEmpty() && compoundRoot != root) {
                            items.add(
                                DictionaryItem(
                                    key = "${compoundRoot}_Noun_CompoundRoot",
                                    lemma = lowerLemma,
                                    root = compoundRoot,
                                    pronunciation = compoundRoot,
                                    primaryPos = "Noun",
                                    secondaryPos = "None",
                                    attributes = RA_COMPOUND_P3SG_ROOT or RA_DUMMY or (inferredAttrs and RA_INVERSE_HARMONY),
                                    index = 0,
                                    referenceItem = item,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // Resolve Ref: links (non-dropped LastVowelDrop variants or circumflex variants).
        for (ref in pendingRefs) {
            val direct = byKey[ref.refKey]
            if (direct != null) {
                ref.item.referenceItem = direct
            } else {
                byKey["${ref.refKey}_${lowerTr(ref.item.primaryPos)}"]?.let { ref.item.referenceItem = it }
            }
        }
        return items
    }

    private const val MODIFIER_ATTR_MASK = RA_DOUBLING or RA_LAST_VOWEL_DROP or RA_PROGRESSIVE_VOWEL_DROP or
        RA_INVERSE_HARMONY or RA_VOICING or RA_COMPOUND_P3SG or RA_COMPOUND_P3SG_ROOT

    private val SPECIAL_ROOT_KEYS = hashSetOf(
        "ben_Pron_PersonalPron", "sen_Pron_PersonalPron", "demek_Verb", "yemek_Verb", "imek_Verb",
        "birbiri_Pron_QuantitivePron", "çoğu_Pron_QuantitivePron", "öbürü_Pron_QuantitivePron", "birçoğu_Pron_QuantitivePron",
    )

    private fun isNonDroppedLastVowelDropVariant(item: DictionaryItem): Boolean {
        val ref = item.referenceItem
        return ref != null &&
            (ref.attributes and RA_LAST_VOWEL_DROP) != 0 &&
            (item.attributes and RA_LAST_VOWEL_DROP) == 0 &&
            item.root == ref.root
    }

    private fun generateSpecialRootTransitions(item: DictionaryItem, graph: MorphotacticsGraph): List<StemTransition> {
        val origAttrs = computePhoneticAttributes(item.pronunciation)
        val unmodifiedState = graph.getRootState(item, origAttrs)

        return when (item.key) {
            "ben_Pron_PersonalPron", "sen_Pron_PersonalPron" -> {
                val modSurface = if (item.root == "ben") "ban" else "san"
                listOf(
                    StemTransition(item.root, item, origAttrs or PA_UNMODIFIED_PRONOUN, unmodifiedState),
                    StemTransition(modSurface, item, computePhoneticAttributes(modSurface) or PA_MODIFIED_PRONOUN, graph.pronPers_Mod_S),
                )
            }
            "demek_Verb", "yemek_Verb" -> {
                val modSurface = if (item.root == "de") "di" else "yi"
                listOf(
                    StemTransition(item.root, item, origAttrs, graph.vDeYeRoot_S),
                    StemTransition(modSurface, item, computePhoneticAttributes(modSurface), graph.vDeYeRoot_S),
                )
            }
            "imek_Verb" -> listOf(StemTransition(item.root, item, origAttrs, graph.imekRoot_S))
            "birbiri_Pron_QuantitivePron", "çoğu_Pron_QuantitivePron", "öbürü_Pron_QuantitivePron", "birçoğu_Pron_QuantitivePron" -> {
                val modSurface = when (item.root) {
                    "birbiri" -> "birbir"
                    "çoğu" -> "çok"
                    "öbürü" -> "öbür"
                    else -> "birçok"
                }
                listOf(
                    StemTransition(item.root, item, origAttrs or PA_UNMODIFIED_PRONOUN, graph.pronQuant_S),
                    StemTransition(modSurface, item, computePhoneticAttributes(modSurface) or PA_MODIFIED_PRONOUN, graph.pronQuantModified_S),
                )
            }
            else -> listOf(StemTransition(item.root, item, origAttrs, unmodifiedState))
        }
    }

    private fun generateStemTransitions(item: DictionaryItem, graph: MorphotacticsGraph): List<StemTransition> {
        if (item.key in SPECIAL_ROOT_KEYS) return generateSpecialRootTransitions(item, graph)

        if ((item.attributes and MODIFIER_ATTR_MASK) == 0) {
            var phonetic = computePhoneticAttributes(item.pronunciation)
            if (isNonDroppedLastVowelDropVariant(item)) phonetic = phonetic or PA_EXPECTS_VOWEL or PA_CANNOT_TERMINATE
            return listOf(StemTransition(item.root, item, phonetic, graph.getRootState(item, phonetic)))
        }

        var modifiedSeq = item.root
        var originalAttrs = computePhoneticAttributes(item.pronunciation)
        var modifiedAttrs = originalAttrs
        var unmodifiedRootState: MorphemeState? = null
        var modifiedRootState: MorphemeState? = null

        // Apply Voicing BEFORE Doubling (ret -> red -> redd, tıp -> tıb -> tıbb, zıt -> zıd -> zıdd).
        if ((item.attributes and RA_VOICING) != 0 && modifiedSeq.isNotEmpty()) {
            val last = modifiedSeq[modifiedSeq.length - 1]
            val voiced = if (modifiedSeq.endsWith("nk")) 'g' else voiceChar(last)
            if (voiced != last) {
                modifiedSeq = modifiedSeq.substring(0, modifiedSeq.length - 1) + voiced
                modifiedAttrs = modifiedAttrs and (PA_LAST_VOICELESS_STOP or PA_LAST_VOICELESS).inv()
                modifiedAttrs = modifiedAttrs or PA_LAST_VOICED or PA_EXPECTS_VOWEL or PA_CANNOT_TERMINATE
                originalAttrs = originalAttrs or PA_EXPECTS_CONSONANT
            }
        }

        if ((item.attributes and RA_DOUBLING) != 0 && modifiedSeq.isNotEmpty()) {
            val last = modifiedSeq[modifiedSeq.length - 1]
            modifiedSeq += last
            originalAttrs = originalAttrs or PA_EXPECTS_CONSONANT
            modifiedAttrs = modifiedAttrs or PA_EXPECTS_VOWEL or PA_CANNOT_TERMINATE
        }

        if ((item.attributes and RA_LAST_VOWEL_DROP) != 0 && modifiedSeq.length >= 2) {
            val last = modifiedSeq[modifiedSeq.length - 1]
            if (!isVowel(last)) {
                modifiedSeq = modifiedSeq.substring(0, modifiedSeq.length - 2) + last
                if (item.primaryPos != "Verb") {
                    originalAttrs = originalAttrs or PA_EXPECTS_CONSONANT
                } else {
                    unmodifiedRootState = graph.verbLastVowelDropUnmodRoot_S
                    modifiedRootState = graph.verbLastVowelDropModRoot_S
                }
                modifiedAttrs = modifiedAttrs or PA_EXPECTS_VOWEL or PA_CANNOT_TERMINATE
            }
        }

        if ((item.attributes and RA_INVERSE_HARMONY) != 0) {
            originalAttrs = (originalAttrs and PA_VOWEL_BACK.inv()) or PA_VOWEL_FRONT
            modifiedAttrs = (modifiedAttrs and PA_VOWEL_BACK.inv()) or PA_VOWEL_FRONT
        }

        if ((item.attributes and RA_PROGRESSIVE_VOWEL_DROP) != 0 && modifiedSeq.length > 1) {
            modifiedSeq = modifiedSeq.substring(0, modifiedSeq.length - 1)
            if (containsVowel(modifiedSeq)) modifiedAttrs = computePhoneticAttributes(modifiedSeq)
            modifiedAttrs = modifiedAttrs or PA_LAST_LETTER_DROPPED
        }

        val unmodState = unmodifiedRootState ?: graph.getRootState(item, originalAttrs)
        val modState = modifiedRootState ?: graph.getRootState(item, modifiedAttrs)

        val original = StemTransition(item.root, item, originalAttrs, unmodState)
        val modified = StemTransition(modifiedSeq, item, modifiedAttrs, modState)

        if (original.surface == modified.surface && original.phonetic == modified.phonetic && original.to === modified.to) {
            return listOf(original)
        }
        if (isNonDroppedLastVowelDropVariant(item) && (item.attributes and RA_VOICING) != 0) return listOf(modified)
        return listOf(original, modified)
    }

    /**
     * Generates all surface stem transitions for the parsed dictionary items and indexes them by surface.
     * Values keep the TypeScript insertion order per surface (it decides DFS order).
     */
    fun buildStemIndex(items: List<DictionaryItem>, graph: MorphotacticsGraph): StemIndex {
        // LinkedHashMap: fuzzy.ts builds its stem trie in Map insertion order (decides search order and budgets).
        val stems = LinkedHashMap<String, Any>(items.size * 2)
        var maxStemLength = 0
        for (item in items) {
            if (item.root.isEmpty()) continue
            for (tr in generateStemTransitions(item, graph)) {
                if (tr.surface.isEmpty()) continue
                if (tr.surface.length > maxStemLength) maxStemLength = tr.surface.length
                val existing = stems[tr.surface]
                if (existing == null) {
                    stems[tr.surface] = tr
                } else if (existing is ArrayList<*>) {
                    @Suppress("UNCHECKED_CAST")
                    (existing as ArrayList<StemTransition>).add(tr)
                } else {
                    stems[tr.surface] = arrayListOf(existing as StemTransition, tr)
                }
            }
        }
        return StemIndex(stems, maxStemLength)
    }
}

/** surface -> StemTransition, or ArrayList<StemTransition> when several stems share the surface. */
class StemIndex(val stems: Map<String, Any>, val maxStemLength: Int)
