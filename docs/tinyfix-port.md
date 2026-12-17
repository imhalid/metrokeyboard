# tinyfix-tr in Metro Keyboard

tinyfix-tr (github.com/imhalid/tinyfix-tr, the author's offline Turkish autocorrect engine, TypeScript) ported to
pure Kotlin with exact parity, and wired into the keyboard for Türkçe. Engine: `app/src/main/java/com/metrokeyboard/engine/tinyfix/`
(port), `engine/Tinyfix.kt` (the keyboard's wrapper); tests: `app/src/test/java/com/metrokeyboard/tinyfix/` (port parity),
`TinyfixInputTest.kt` / `TinyfixTimingTest.kt` (keyboard wiring); data: `app/src/main/assets/tinyfix/`; golden:
`app/src/test/resources/tinyfix/golden/`. The port was developed in a separate copy of the keyboard and brought over
whole; the original plan is at the end.

## How the keyboard uses it

Contract of the integration (code: `InputLogic` "Turkish: tinyfix" section, `Tinyfix`, `Engines`, `MetroIME`,
`MetroSpellChecker`):

- Loading: `Engines` loads tinyfix on its worker right after the Turkish dictionary (lexicon.bin/morph.bin
  memory-mapped, `noCompress` bin/tfx); until then the keyboard's own `Suggester` corrects alone. The context model is
  loaded on the worker while its setting is on and dropped when it is turned off. One `Tinyfix` per process, shared by
  the keyboard and the spell checker; every call goes through one lock (UI-thread callers wait ≤ 20 ms, the suggestion
  thread ≤ 60 ms). When the lock is missed at a word end the word stays as typed (the dictionary alone could "correct"
  a valid inflection tinyfix would have vetoed); the bar may still show the dictionary's suggestions.
- At each word end (`finishWord`): window = text from the sentence start + the typed word; `check(range = the word,
  no context)`. Fixes that end at the window end are applied even when they start in committed text (a join:
  "hiç bir" → "hiçbir" deletes the committed "hiç " too); one that starts inside the word keeps the word's front
  ("ali'yle'ydi": the replaced span and the undo span start at the word start at the latest). No fix and the morphology knows the word → the
  dictionary's autocorrection is vetoed (and the word is not auto-learned). Otherwise `Suggester` decides as before
  (keyboard-proximity typos, English). Typo rewrites (tinyfix `yazim`, or a `Suggester` change that is more than
  case/marks) are remembered per sentence as `priorTypoOriginals` for the sentence pass.
- Sentence pass: at `. ! ?`, enter, double-space period, and after ~1 s without edits (MetroIME timer), on the
  worker: `check(sentence, context = setting, priorTypoOriginals)`. The window is clipped to the text typed (or
  dictated) since the field started or the cursor last moved, from a word start (`InputLogic.RegionSink` counts it);
  pre-filled, pasted and edit-panel-edited text is never rewritten, and no pass runs with a word character right after
  the cursor or while dictated words are composing (`onExternalComposing`). Applied only when no word is being typed, by
  re-reading the text before the cursor: the checked sentence must still be there exactly (possibly followed by text
  typed since, ≤ 200 chars); the tail from the first fix is replaced via `TextSink.replaceBefore`, which reads again
  inside the batch edit and aborts on any difference. Undoable by backspace only when nothing was typed since and
  within 5 s; such an undo keeps the spans for this field only (the pass judged one sentence), nothing is stored.
  Results of a pass are dropped when a newer pass starts or the cursor moves.
- Undo: backspace right after a tinyfix change restores the whole original span (possibly two words, or a sentence
  tail) and the span is kept: never changed again in this field, and (unless incognito) `ignore`d by tinyfix and
  stored with the history's protected words (spans included), which are re-ignored at load. Learned words and
  personal-dictionary additions are ignored, personal-dictionary deletions unignored, "reset suggestions" clears them.
- Never touched: shortcut triggers, words picked from the bar and shortcut phrases (kept), any non-blank run that
  looks like an address/handle/path/code (`Tinyfix.isCodeLike`; tinyfix also skips backtick code spans and words
  glued to `@ / # _ \ digits`), password fields and any field without autocorrect. Incognito: corrections work,
  nothing is learned, ignored or stored.
- Sentence rules (setting, default on): they cost ~40–60 % of a call and do two things: capitalise the first word of
  the text, and give names and abbreviations their capitals ("ankaraya" → "Ankara'ya", "nato" → "NATO",
  "istanbulda" → "İstanbul'da"). Without them a lowercase name never gets its apostrophe, so they stay on; the
  first-word capital (also when merged into another fix: "herkez" → "Herkes") is taken out again by
  `Tinyfix.withoutSentenceCap` unless the word is mostly written capitalised (capitalShare ≥ 0.5) or all caps,
  because the keyboard's autocap owns sentence starts (it follows the field and the user's setting).
- Suggestion bar (suggestion thread): tinyfix's fix of the word is the bold item; a word the morphology knows is
  shown as a word (bold, no "tap to learn"); for a dead-end word (no dictionary completion) tinyfix's ranked flag
  suggestions follow the dictionary's first candidate. Joins into committed text are not offered in the bar.
- Spell checker: Turkish word validity includes the morphology; sentence-level suggestions come from `inspect()` per
  sentence (fixes as recommended suggestions over their span, grammar-error attribute on API 31+ for
  apostrophe/joining/punctuation; flags with ranked suggestions; other words looked up as single words).
- Voice typing (Türkçe): each committed phrase goes through `check(range = the phrase)` (same setting); the pause
  pass then sees it in sentence context.

Timings (JVM, desktop, `TinyfixTimingTest`): load 50–220 ms (cold), context model 16–48 ms; per word at space
~0.13–0.17 ms (~0.11 ms without sentence rules); suggestion bar ~0.2 ms per key; sentence pass ~0.3 ms (rules) /
~18 ms (context model) per sentence. x86_64 emulator: load ~360–380 ms, context model ~21 ms. APK: +9.4 MB (assets
stored uncompressed for mmap). Phones: expect 3–6× (the context pass runs only on the worker).

| Phase | State |
|---|---|
| P0 tools, data, golden | done |
| P1 validity (turkish, lexicon, ALX1 decoder, morphology without fuzzy) | done, exact parity |
| P2 sync corrector + `TurkishAutocorrect` adapter (+ fuzzy.ts, pulled forward from P3: the sync path calls it) | done, exact parity |
| P4 sentence.ts | done, exact parity |
| P3 inspect flags / rankedSuggestions | done, exact parity |
| P5 context model (converter, pure-Kotlin int8 runner, context pass) | done; runner ≤ 9.5e-7 from onnxruntime, decisions exact |

## P0

- `tools/fetch_tinyfix_data.sh [--force]`: lexicon.bin, morph.bin, known.tsv, context.onnx from
  `huggingface.co/imhalid/tinyfix-tr` at d1e88233bc0c64e697a996833a21de144d4f1c18 (the npm package's pin), sha256
  checked (LFS oids from the HF tree API; known.tsv is not LFS, its hash is of the pinned file). context.onnx goes
  to `tools/.cache/` (not shipped); with `TINYFIX_REPO=<tinyfix-tr checkout>` the script then runs
  `tools/convert_context.py` → `context.tfx` + `ctx_vocab.txt` in the assets (output sha256s pinned in the script;
  the converter is deterministic).
- `app/build.gradle.kts`: `noCompress += "bin"`; `TinyfixAssets.map()` memory-maps via `AssetManager.openFd`
  (falls back to reading when compressed). In the debug APK lexicon.bin/morph.bin are `Stored`. context.onnx and
  known.tsv stay deflated (P5 replaces context.onnx with a converted file anyway).
- Licences: `assets/tinyfix/NOTICE.txt` (CC BY-SA 4.0 data, Wikipedia + OpenSubtitles/OPUS credit, Zemberek),
  `assets/tinyfix/LICENSE-zemberek.txt` (Apache 2.0 notice), README Credits updated.
- `tools/make_golden.ts`: run with node ≥ 22.18 from a tinyfix-tr checkout (`npm install` first):
  `node <keyboard>/tools/make_golden.ts` (`--repo`, `--assets`, `--out` optional). Takes ~15 s. Output (4.6 MB):
  - `p1_lexicon.tsv`: totals; `W form count exactCount capitalShare` for 24 edge forms + 12,000 bench tokens
    (seeded sample of ~30k unique lowercased tokens of the bench rows) + sample-valid/wrong (15,326 forms);
    `P first second pair` for 8,000 sampled adjacent bench word pairs + 5 fixed (8,005).
  - `p1_morph.tsv`: `form isWord priorCount analyses` (analyses `stem|pos|m1+m2` joined by `;`, DFS order) for edge
    forms + sample-valid (3,000) + sample-wrong (483) + 6,000 sampled bench tokens (9,414 forms).
  - `p2_correct.tsv`: every row of bench/dev/*.jsonl (10 files), bench/conversation/clean.jsonl and
    bench/handwritten/neon-v1.jsonl (7,663 rows). `R file id input output`, then `C start end kind margin original
    replacement` per raw `Corrector.correct()` correction (3,763 total: marks 1690, known 540, typo 411, split 372,
    join 293, apostrophe 256, punct 201). Settings = what `TdkaiEngine.check()` uses without a context model:
    `{...CAREFUL, contractions: false, sentenceCase: true}`. Engine-level `Fix` filtering/kind mapping
    (pkg/src/engine.ts filterCorrections) is pure and not in the golden; derive it in Kotlin.
  - `p2_correct_nosentence.tsv`: the same rows with `sentenceCase: false` (no sentence.ts code runs):
    `R file id` + `C` lines (3,564 corrections, no `punct`); output text = input with the C replacements applied
    (asserted by the generator). Lets P2 reach parity before sentence.ts (P4).
  - `p3_inspect.tsv`: same rows in the same order: `R file id`, then `F start end reason original sugg1|sugg2…`
    (235 flags). inspect()'s corrections equal correct()'s for every row, so they are only written (`X output` + `C`
    lines) where they differ — currently never.
  - Fields are escaped (`\\ \t \n \r`); numbers are JS `String(x)`, so `toDouble()` gives the same bits.
  - `fixtures/`: ALX1 test lexicon of lexicon-binary.test.ts (+ its `toTsv()`), empty ALX1, AMR1 of the Zemberek
    .dict texts, AMR2 mini dictionary with the prior of morphology.test.ts (+ exact priorCounts), and
    `fixtures/dict/` (tinyfix-tr data/morph .dict files and sample-valid/wrong lists). The Kotlin port has decoders
    only, so encoder round-trips use these TypeScript-encoded bytes.

## P1 — what is ported

`Js.kt` (JS trim/`\s` whitespace, Number(), parseInt, Math.round, ToUint32, TextDecoder BOM drop), `Turkish.kt`
(turkish.ts), `Lexicon.kt` (lexicon.ts incl. fromTsv/toTsv), `BinaryLexicon.kt` (lexicon-binary.ts decoder, reads
straight from a ByteBuffer; only CSR tables and block/bucket index go on the heap),
`morphology/`: `Types.kt`, `Phonetics.kt`, `Dictionary.kt` (parseDictionaries, inferAttributes, stem transitions,
buildStemIndex), `Morphotactics.kt`, `Analyzer.kt`, `Binary.kt` (AMR1/AMR2 decoder), `Prior.kt` (runtime + MST1
decoder), `TurkishMorphology.kt` (index.ts without fuzzySearch).

Port conventions (keep them in later phases):
- Names and statement order follow the TypeScript 1:1. The morphotactics graph body was converted mechanically;
  only the split into `buildPartN()` methods is new (JVM 64 KB method limit). Outgoing-transition order decides
  DFS order and therefore analyze() order — never reorder transitions.
- PrimaryPos/SecondaryPos are Strings, as in TS. Maps whose iteration order matters are LinkedHashMap.
- Counts and probabilities are Double; exp/log via `StrictMath` (fdlibm, bit-identical to V8 so far); rounding via
  `Js.round`, never Kotlin's half-even `round()`.
- Casing only through `Turkish.lowerTr/upperTr` (no Locale-dependent or plain `lowercase()` on user text).
- Bloom hash: Int arithmetic for Math.imul, `ushr` for `>>>`, unsigned modulo via `toLong() and 0xFFFFFFFF`.
- `SurfaceCache` is shared between a transition and its copyOutgoing copies (as the TS arrays are); "not computed"
  vs null is tracked explicitly.
- Nothing is thread-safe (BinaryLexicon last-lookup cache, analyzer word cache, graph surface caches, prior cache):
  use one engine instance under one lock / on one worker, like Suggester.

## P1 — parity and tests

All exact (Doubles compared bit for bit), JVM 25 (Android Studio JBR):

| check | result |
|---|---|
| lexicon size / pairCount | equal |
| count + exactCount + capitalShare, 15,326 forms | 15,326 / 15,326 |
| pair(), 8,005 pairs | 8,005 / 8,005 |
| morph isWord, 9,414 forms | 9,414 / 9,414 |
| morph priorCount | 9,414 / 9,414 |
| morph analyze (full list, order included) | 9,414 / 9,414 |
| morphology.test.ts port (13 tests; fuzzy test deferred to P3) | pass; sample-wrong 13/483 accepted (2.69 %), sample-valid 2080/3000 — same numbers and same accepted words as `node --test` |
| lexicon-binary.test.ts decoder checks + toTsv() equal to TS | pass |
| AMR1 (TS-encoded) vs .dict text: isWord + analyze | identical |

Known differences: none found. Edge-case behaviour ported but not exercised by data: JS `[...word]` code-point vs
UTF-16 indexing in `markVariants`, symbol ids out of range in MST1 ("undefined" in JS, "null" in Kotlin).

## Timings (JVM, desktop, after JIT warm-up unless noted)

- lexicon.bin load (mmap + header + CSR decode + bucket index): 1.7 ms warm, 24 ms first load in the test JVM.
- morph.bin load (AMR2 decode + prior + stem index over the graph): 30 ms warm, 84 ms first load.
  TS reference on node: .dict load 192 ms, AMR1 load 70 ms.
- isWord: 2.3 µs/word uncached, 0.06 µs cached; analyze: 8 µs/word; lexicon.count: 0.35 µs/word
  (TS: isWord 14.8 µs uncached / 0.14 µs cached on the sample-valid list).
- Expect several times slower on a phone and with a cold JIT: load on the worker thread.

## P2 / P4 — what is ported

- `Correction.kt` (CandidateKind with the TS ids, `Correction` data class), `Settings.kt` (Settings, CAREFUL,
  BALANCED from engine.ts), `KnownMisspellings.kt` (known.ts), `rules/TurkishRules.kt` (turkish-rules.ts),
  `rules/ProperNames.kt` (proper-names.ts; sets and CANONICAL_PHRASES converted mechanically, order kept),
  `SentenceRules.kt` (sentence.ts; the 2,000-line applySentenceRules is split into per-step methods of a private
  class, statement order unchanged), `morphology/Fuzzy.kt` (fuzzy.ts: `FuzzyMorphSearch`,
  `FuzzyCost.turkishEditCost`, `TurkishMorphology.fuzzySearch`).
- `Corrector.kt`: correct(), inspect() (corrections only), runCorePass, check(), knownFix, pronounAlso, candidates()
  whole (addSplits, addApostrophes, joinCandidate, addShortWordTypos, addQuestionParticleTypoSplits,
  addTwoWordGluedSplits, addDoubleVowelDrops, addQuestionHarmony, oneEdit, effectiveCount), typoCandidatesFor,
  withSentenceRules. `WordValidator` mirrors the TS interface (optional methods → null / `supportsFuzzySearch`);
  `MorphologyValidator` wraps `TurkishMorphology` (the Corrector constructor taking a TurkishMorphology does it).
  (P3/P5 filled the remaining seams, see below.)
- `TurkishAutocorrect.kt` (pkg/src/engine.ts): `check(text, rangeFrom, rangeTo, kinds, mode,
  autoMarked, context, priorTypoOriginals)`, `inspect` (same + flags), CAREFUL/BALANCED, settingsFor (sentence rules on by default,
  contractions only with `KISALTMA`), filterCorrections (code spans, ignore list, overlap), mapCorrectionKind,
  marginToConfidence, correctionScope, applyFixes, ignore/unignore. `load(lexicon: ByteBuffer, morph: ByteBuffer?,
  knownTsv)` and `load(AssetManager)`.
- Conventions added: every JS regex goes through `Js.re(source, flags)` (JS `$` = `\z`, `^` = `\A`, JS `.`, `\s`,
  ASCII `\w`/`\b`; Java `[`/`&` inside classes escaped; no `i` flag — write case variants out, JS and Java fold ı/İ
  differently). Optional regex groups tested with `!== undefined` in TS use `groups[n] != null`, never
  `groupValues` (that gives ""). Sort comparators return the sign of the TS difference (±0 → 0, stable like V8).
  `Math.pow` → `JsPow.pow` (V8's fdlibm e_pow.c port; Java's StrictMath.pow differs in the last bit for ~3.5 % of
  inputs, which showed in P5 flag features; `js_pow.tsv` checks 4,013 node values incl. special cases). `Dictionary.buildStemIndex` is a LinkedHashMap
  now: the fuzzy trie is built in TS Map order, which decides search order and step budgets.

## P2 / P4 — parity and tests (JVM 25)

| check | result |
|---|---|
| `p2_correct_nosentence.tsv` (sentenceCase off), 7,663 rows | 7,663 / 7,663 rows; 3,564 / 3,564 corrections exact, margins bit-identical |
| `p2_correct.tsv` (npm default: CAREFUL + sentenceCase), 7,663 rows | 7,663 / 7,663 rows; 3,763 / 3,763 corrections exact (incl. 201 punct), margins bit-identical, output text equal |
| `p4_sentence.tsv` (applySentenceRules inputs/outputs recorded in node, `tools/make_golden_sentence.ts`) | all rows, 3,763 corrections |
| `p2_fuzzy.tsv` (`tools/make_golden_fuzzy.ts`): fuzzySearch (1,15)/(1,30)/(2,40) ordered output, turkishEditCost | 4,510 / 4,510 calls, 5,161 / 5,161 pairs, bit-identical |
| sentence.test.ts (6 tests), morphology.test.ts fuzzySearch test | pass |
| corrector.test.ts: rule helpers, synthetic regression (own TSV lexicon + stub validator, assertions unchanged), contraction kind | pass |
| corrector.test.ts lexicon cases (fixes, keeps, v5 fixes/keeps, contractions, autoMarked, plain two-word rules, ol-, unique mark variant, 41 sentenceCase TDK cases) | 180 / 180; TS uses the unshipped data/work TSV lexicon, so `tools/make_golden_corrector_tests.ts` re-baselines them on the shipped files (`p2_corrector_cases.tsv`); TS on the shipped data meets all 180 original expectations, Kotlin equals TS on all, idempotent |

The context-model and inspect() tests of corrector.test.ts are ported in P3/P5 (below). Known differences: none.

Accuracy on the shipped data (`GoldenP2Test` prints the bench/run.ts `--no-inspect` table per directory/class;
identical for TS since parity is exact). Default settings (sentenceCase on) — sentenceCase off in parentheses:
dev/typo fixed 81.0 % (82.5), dev/ascii_word 81.8 % (86.5), dev/split_join 93.7 % (98.0), dev/de_da_split 82.3 %
(85.3), dev/apostrophe 68.3 % (71.0); wrong-change on clean text: dev/clean 4.6 % (2.2), conversation/clean 4.9 %
(3.5), handwritten/clean 0 %. The bench "right" texts don't follow sentence casing, so sentenceCase on scores worse
on bench but is what the package (and the keyboard) uses.

## P2 / P4 timings (JVM, desktop, after JIT warm-up)

- Load `TurkishAutocorrect` (lexicon mmap + known.tsv parse + morph.bin): ~100 ms; heap +19 MB after load
  (lexicon.bin / morph.bin bytes are mmapped, off-heap); +38 MB after ~26k checks (bounded caches: analyzer 65,536
  words, fuzzy 4,096 queries, graph surface caches, lazy fuzzy stem trie). P1 numbers above still hold.
- `check(window, range = last word)`, window = sentence start → current word (avg 8.3 words, all 7,663 bench rows):
  sentence rules on mean 0.50 ms, median 0.38 ms, p95 1.2 ms, max ~10 ms; sentence rules off mean 0.21 ms,
  median 0.15 ms, p95 0.55 ms. Full sentence: mean 0.47 ms, median 0.31 ms, p95 1.3 ms. sentence.ts is ~60 % of
  the cost. Golden run: 0.30 ms/row (sentenceCase off), 0.78 ms/row (on). fuzzySearch 0.34 ms/call uncached.
- Expect several times slower on a phone: run check() on the worker, never on the UI thread.

## P3 — inspect flags

- `Corrector.kt`: isAttestedOovInflection, detectFlag / detectFlagDetailed (flag + per-suggestion
  `TypoCandidateMeta` + core scores for the context re-rank), rankedSuggestionsFor (pool of rule candidates,
  3-letter swaps/insertions/substitutions, fuzzySearch (1,30) then (2,40), oneEdit fallback; score
  `log(eff) − 3.6·editCost − extra + pairBonus + morphPenalty + voicePenalty`, stable sort, display dedupe).
  `inspect()` returns flags; `TurkishAutocorrect.inspect` filters them (range, kinds: only with `YAZIM`, code spans,
  ignore list, overlap with fixes, ≤ 5 suggestions).
- Parity: `GoldenP3Test` 7,663 / 7,663 rows, 235 / 235 flags exact (invalid 206, rare 29; suggestions and order);
  inspect()'s corrections equal correct()'s. ~0.5 ms/row on the JVM.
- Tests ported: pkg/test/inspect.test.ts tests 1–2 (`TurkishAutocorrectTest.inspect*`, synthetic bundle encoded by
  `tools/make_inspect_fixture.ts` → `fixtures/inspect_*`; the worker test has no Kotlin equivalent) and the
  corrector.test.ts inspect() test (`ContextPassTest.inspectFlagsOnShippedDataAndContextRerank`).

## P5 — context model

What is ported / added:
- `tools/convert_context.py` (+ dependency-free `tools/onnx_proto.py`): context.onnx → `context.tfx` (flat
  little-endian tensor file, format in the script docstring: int8 token embedding + row scales, uint8 MatMulInteger
  weights with scale/zero point, biases, LayerNorm params, folded calibration recovered by probing the graph) and
  `ctx_vocab.txt` (8,192 subwords, line = id). The converter checks the graph is the ContextScorerV3 layout (28 DQL,
  29 MatMulInteger, LN eps, GELU constants, attention scale, masks) and fails loudly otherwise.
- `context/Context.kt` (context.ts): ContextKind, TypoCandidateMeta, NameCandidateMeta, ContextQuery,
  `SubwordVocab.encode` (encodeSubwords), `ContextFeatures` (morphFeatureBits, buildContextFeatures — 26 features,
  packSubwords), `ContextRunner` (packed rows → scores) and `ContextScorer` interfaces, `ContextModel` (score()).
  A future onnxruntime-android runner only has to implement `ContextRunner`.
- `context/ContextWeights.kt` (tfx reader), `context/KotlinContextRunner.kt` (pure-Kotlin int8 inference, see its
  KDoc), `context/Erf.kt` (fdlibm erf, `MlasErf`, `MlasSoftmax`).
- `Corrector.correctWithContext` / `inspectWithContext` (correctAsync / inspectAsync, synchronous: the scorer is
  called 1–3 times per text with all queries batched, always in the TypeScript call order, also when empty):
  runAsyncPass, contestedSpans (marks / de-da / ki / mi, split and join), typo override / ambiguous / rescue,
  priorTypoOriginals (pause pass), contextVeto on join/split, per-regime contextOffsets, the name pass
  (collectAmbig → `name` queries → preDecidedAmbig through `withSentenceRules`), flag re-ranking with the
  prior-aware counts (`score + 0.65·core`).
- `TurkishAutocorrect`: `contextScorer` (attach/detach any time, `hasContext`), `check(..., context = true,
  priorTypoOriginals)` and `inspect(..., context = true, ...)`; `TinyfixAssets.contextModel(assets, threads)` loads
  the model. `noCompress += "tfx"`.

Assets: `context.tfx` 2,892,580 B + `ctx_vocab.txt` 69,845 B replace `context.onnx` (3,016,774 B, now only in
`tools/.cache/`). On the heap the runner keeps ~8.5 MB of weights (≈1.95 M weights unpacked to IntArray rows for the
vectorizing loops, 786 KB int8 embedding table) plus activation buffers of 8.3 KB per batched token (≈2 MB for
typical calls; they grow to the largest call seen).

Parity (`tools/make_golden_context.ts`: correctAsync on every bench row and inspectAsync on the 225 rows sync
inspect() flags, with context.onnx in onnxruntime-node 1.20.1, CAREFUL + sentenceCase; every scorer call is recorded
with its queries, features, packed tensors (first 600) and ORT scores):

| check | result |
|---|---|
| encodeSubwords, 28,700 texts | identical |
| packSubwords (ids, segments, float features), 600 calls | identical |
| KotlinContextRunner vs ORT scores, 7,971 calls / 26,151 rows (same batches) | max abs diff 9.5e-7, mean 2e-10; all rows ≤ 1e-6 |
| correctWithContext on recorded ORT scores, 7,663 rows | 7,663 identical: every scorer call (left/right/candidates/26 features bit for bit), corrections with margins bit for bit, output |
| inspectWithContext on recorded ORT scores, 225 rows | 225 identical incl. flags and re-ranked suggestion order (127 flags re-ranked) |
| correctWithContext with the Kotlin runner's own scores, 7,663 rows | 7,663 identical decisions/corrections/outputs to TypeScript + ORT (0 mismatches) |
| corrector.test.ts context tests (v2 features + contextOffsets, v3 packing + override/ambiguous/rescue/priorTypoOriginals/SOMBAHCEMİ/core-restored context), inspect test | pass (`ContextPassTest`; the v2 character packer `pack()` is not ported, the shipped model is v3) |

How the runner gets there: ORT's optimizer replaces the exported graph's Erf-GELU, Softmax, MatMul and ReduceSum with
fused MLAS kernels whose float rounding differs from the textbook formulas by ~1e-7, and per-tensor dynamic
quantization turns such ulps into flipped uint8 codes (first attempt: max diff 0.065). The runner reproduces those
kernels (MLAS erf/exp polynomials with FMA, 8-lane softmax sums, FMA dot-product chains, 4-row ReduceSum groups) and
quantizes over the whole batch incl. padding exactly like DynamicQuantizeLinear.

Accuracy, auto-fix table of bench/run.ts (CAREFUL + sentenceCase; context off = `correct`, on = `correctWithContext`
with the Kotlin runner, identical to TypeScript + ORT):

| class | fixed off → on | wrong-change off → on |
|---|---|---|
| dev/typo | 81.0 → 85.3 % | 6.5 → 6.3 % |
| dev/ascii_sentence | 76.0 → 78.5 % | 24.0 → 21.5 % |
| dev/ascii_word | 81.8 → 82.8 % | 8.3 → 8.5 % |
| dev/ki | 84.3 → 86.4 % | 6.4 → 7.1 % |
| dev/de_da_join | 74.7 → 75.0 % | 5.3 → 5.7 % |
| dev/split_join | 93.7 → 93.3 % | 6.0 → 6.3 % |
| handwritten/de_da | 73.3 → 76.7 % | 0 → 0 % |
| handwritten/ascii | 90.0 → 87.5 % | 2.5 → 5.0 % |
| dev/clean, conversation/clean (false changes) | — | 4.6 → 4.7 %, 4.9 → 5.0 % |

(apostrophe, de_da_split, mi, handwritten apostrophe/ki/mi/misspelling/split_join/clean unchanged; full tables in
the `GoldenP5Test` output.)

Timings (JVM 25, i7-1355U laptop, warm, best of 5; padded batches as the corrector builds them, 33.5 tokens/row):
- Runner: 219 µs/token single thread ≈ 7.4 ms per candidate row; `threads = 4`: ≈ 6.1 ms/row (calls average
  3.6 rows and every quantized layer needs a global min/max barrier, so splitting rows over a pool gains little).
- Context pass: 16 ms of model time per ambiguous word (2.14 candidates on average); `correctWithContext` on bench
  rows that have context queries 38 ms/row vs 0.43 ms for `correct`.
- Model load (tfx parse + weight unpacking + vocab): 8 ms warm on the JVM; expect tens of ms cold on a phone.
- Profile: int matmul ~45 % (four weight rows per pass, one IntArray per row so C2 vectorizes: ~17–24 GMAC/s; the
  first ShortArray version did not vectorize and ran 2.5× slower), MLAS-erf GELU ~20 %, attention ~20 %.
- Phone estimate: ART vectorizes these loops less (NEON 128-bit vs AVX2) and big cores are slower: expect 3–6×,
  i.e. ~50–100 ms per ambiguous word, ~0.1–0.3 s for a sentence with a few ambiguities. Background only, never
  on the per-keystroke path.

## Integration notes (as planned during the port)

- At each space / word commit: `check(window, rangeFrom = word start, rangeTo = word end)` without context
  (0.2–0.5 ms JVM). Remember what was rewritten as a typo (`PriorTypo(from, to, original)`).
- At sentence end (`.`, `?`, `!`, newline) or after a typing pause (~600 ms): on a background worker,
  `check(sentence, context = true, priorTypoOriginals = …)` and apply only fixes that do not touch text changed
  since (compare `original` against the current text; `applyFixes` throws on mismatch). Context-decided fixes have
  `byContext = true` and scope `BAGLAM`. Cancel/skip if the user keeps typing.
- Spell-check UI / suggestion strip: `inspect(..., context = true)` in the same background pass; flags carry up to 5
  ranked suggestions.
- Threading: TurkishAutocorrect, Corrector, Lexicon/Morphology caches and KotlinContextRunner are not thread-safe.
  Keep one engine (with its scorer) on one worker thread/executor; `KotlinContextRunner(threads = n)` parallelises
  inside a call only. Load everything (`TurkishAutocorrect.load`, `TinyfixAssets.contextModel`) on that worker;
  the context model loads in ~8 ms warm on the JVM (tfx parse + int unpacking). Close the runner (`Closeable`) when threads > 1.
- Models from Hugging Face instead of the APK: `ContextWeights.parse(ByteBuffer)` / `SubwordVocab.parse(String)` take
  any buffer (`TinyfixAssets.mapFile` for a downloaded file); the context model is optional — without it the engine
  behaves exactly like the sync path.

Regenerate golden after any change to tinyfix-tr or the pinned data: re-run fetch script, then make_golden.ts,
make_golden_fuzzy.ts, make_golden_sentence.ts, make_golden_corrector_tests.ts, make_golden_context.ts (needs
`npm install` incl. onnxruntime-node; ~2 min) and make_inspect_fixture.ts (all from the tinyfix-tr checkout);
`bench_rows.tsv` (file id class right, for the accuracy table) was written from the same bench files.

## Original port plan

Decided with the user: port ALL of tinyfix-tr (github.com/imhalid/tinyfix-tr, the user's own project) to pure Kotlin, in phases,
each phase checked for parity against golden output from the TypeScript engine. The keyboard will also ship
onnxruntime (via sherpa-onnx, arm64-v8a only) for voice typing, so the context model may use ORT — but keep a
`ContextRunner` interface so a pure-Kotlin int8 runner can also be plugged in (write the pure-Kotlin one; ORT
runner is added when the voice work lands).

This directory (/home/imhalid/metrokeyboard-tinyfix) is a COPY of the keyboard used to develop the port in
isolation. Put the engine in `app/src/main/java/com/metrokeyboard/engine/tinyfix/`, tests in
`app/src/test/java/com/metrokeyboard/tinyfix/`, data in `app/src/main/assets/tinyfix/`, scripts in `tools/`.
Do NOT wire it into InputLogic/Engines/MetroIME/SpellChecker here: the real project
(/home/imhalid/metrokeyboard) is being changed by other agents; integration is a final, separate step.
Keep a `PORT_STATUS.md` here up to date (what's ported, parity numbers, known diffs, next step).

Sources: a checkout of github.com/imhalid/tinyfix-tr (the golden scripts run in it); the data files come from
huggingface.co/imhalid/tinyfix-tr via `tools/fetch_tinyfix_data.sh`.
npm package pins HF commit d1e88233bc0c64e697a996833a21de144d4f1c18.

### HF data (main)
| file | bytes | notes |
|---|---|---|
| lexicon.bin | 5,587,966 | ALX1: front-coded unigrams (~652k exact forms), split-CSR bigrams, Bloom tiers for rare forms |
| morph.bin | 337,652 | AMR v2: Zemberek items + prior |
| known.tsv | 353,276 | 11,312 rules; sections MISSPELLINGS, MINED, JOINED/SEPARATE_ALWAYS, CONTRACTION, NAME, ACRO, GIVEN, SURNAME, AMBIG, PHRASE_* |
| context.onnx | 3,016,774 | opset 17: DynamicQuantizeLinear, MatMulInteger, LayerNormalization, Softmax, Erf, Gather, reshape/transpose |

### Entry points
- pkg/src/engine.ts: TdkaiEngine.check/inspect, filterCorrections, mapCorrectionKind, CAREFUL/BALANCED, ignore().
- src/corrector.ts Corrector: correct (l.540), inspect (549), runCorePass (553), check (1539), candidates (1622),
  addSplits/addApostrophes/joinCandidate/knownFix, detectFlag (2700), rankedSuggestionsFor (2861);
  async: correctAsync/inspectAsync/runAsyncPass (644–1310), contestedSpans (1310).
- src/lexicon.ts Lexicon.fromBinary; src/lexicon-binary.ts BinaryLexicon (decoder only, l.508+).
- src/known.ts KnownMisspellings.fromTsv.
- src/morphology/index.ts TurkishMorphology.fromBinary/isWord/analyze/priorCount/fuzzySearch, pulling binary.ts,
  dictionary.ts buildStemIndex, morphotactics.ts (2,297 lines, closure conditions), analyzer.ts, fuzzy.ts
  (FuzzyMorphSearch, turkishEditCost), prior.ts, phonetics.ts.
- src/rules/turkish-rules.ts, src/rules/proper-names.ts (known.ts uses CANONICAL_PHRASES).
- src/sentence.ts applySentenceRules (only with settings.sentenceCase).
- src/context.ts encodeSubwords, packSubwords, buildContextFeatures, ContextModel.score; vocab in context-vocab.ts.

### Context model (py/context_arch.py)
Vocab 8192, int8 embedding 96 → projected 192; segment+position emb, T ≤ 64 (≤53 in practice: CLS+24 left+8 cand+20 right);
5 pre-LN blocks, 6 heads, QKV 192×576, proj 192×192, FFN 512, exact GELU; final LN; 5-way pooling (cand mean/max,
left/right edge, attention pool) → 960; ctx_head + feat_head over 26 features; folded calibration
(prior_bias, regime_inv_temp, inv_temperature). ~1.7M MAC/token, ~60–70M MAC/row at T≈40, 2–4 rows per ambiguous word.
Pure Kotlin must replicate DynamicQuantizeLinear (uint8 per-tensor) + MatMulInteger (int32) exactly; write erf.

### Phases
- P0 tools/assets: tools/fetch_tinyfix_data.sh (pinned commit + sha256) → assets/tinyfix/; tools/convert_context.py
  (protobuf parse of context.onnx → flat context.tfx; vocab → ctx_vocab.txt); tools/make_golden.ts run with node in the
  tinyfix-tr checkout → app/src/test/resources/tinyfix/golden/ (correct + inspect for bench/dev/*.jsonl,
  bench/conversation/clean.jsonl, bench/handwritten). noCompress "bin", mmap via openFd. Licences: Zemberek Apache 2.0
  (LICENSE-zemberek, morphology/NOTICE.md) into assets; lexicon/known CC BY-SA 4.0 credit in README.
- P1 validity (~4.3k lines): turkish.ts, lexicon.ts, BinaryLexicon decoder, morphology (no fuzzy). Tests: morphology.test.ts
  (incl. sample-valid.txt 3000 / sample-wrong.txt 483), lexicon-binary decoder checks, golden isWord/count dumps.
- P2 sync corrector (~4k): known.ts, rules/*, corrector.ts sync path (port candidates() whole), TurkishAutocorrect adapter
  (from engine.ts). JUnit parity: exact start/end/replacement/kind, margin within 1e-9, every bench row; print accuracy table.
- P3 inspect/flags/suggestions (~1.2k): fuzzy.ts, detectFlag, rankedSuggestionsFor.
- P4 sentence.ts (~2k, optional): proper-name/acronym casing, missing space after period. Port sentence.test.ts.
- P5 context (~1.7k): context.ts features, TinyTransformer.kt (pure Kotlin int8), runAsyncPass/contestedSpans.
  Golden: ORT score dumps (tol ~1e-3, same decisions).

### Later integration into the keyboard (not in this copy)
Engines.load(): load tinyfix for tr on the worker, Bundle.tr; InputLogic.finishWord(): window from sentence start + typed
word → correct(); take correction ending at window end (joins may delete committed text); if no correction and word valid
to tinyfix → veto Suggester autocorrection; else keep Suggester's proximity fix. Undo covers multi-word spans; protect()
→ engine.ignore (lowerTr). Learned words → ignore. Suggestion bar: morph-valid counts as word; merge flag suggestions.
MetroSpellChecker: validity + onGetSentenceSuggestionsMultiple via inspect(). Sentence-end background context pass with
TextSink.replaceBefore, re-checking text first. Lock like Suggester (mutable caches).

### Risks
lowerTr/upperTr char-by-char (Locale.ROOT turns İ into i̇ and shifts offsets); JS \s Unicode vs Java ASCII → (?U);
JS Map insertion order → LinkedHashMap; Double everywhere; Bloom hashWord2: Math.imul → Int *, >>> → ushr, unsigned %;
morph index/graph build 200–500 ms on phone → worker; InputConnection races.
