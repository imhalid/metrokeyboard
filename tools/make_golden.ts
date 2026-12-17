/**
 * Golden files for the Kotlin port of tinyfix-tr (com.metrokeyboard.engine.tinyfix).
 *
 * Run with node (>= 22.18, type stripping) from a tinyfix-tr checkout:
 *   cd /path/to/tinyfix-tr && npm install
 *   node /path/to/metrokeyboard/tools/make_golden.ts [--repo .] [--assets <app/src/main/assets/tinyfix>] [--out <golden dir>]
 *
 * Writes into app/src/test/resources/tinyfix/golden/ (all text files are UTF-8 TSV, fields escaped with \\ \t \n \r):
 *   p1_lexicon.tsv      count / exactCount / capitalShare per form, pair counts, totals (lexicon.bin from HF)
 *   p1_morph.tsv        isWord / priorCount / analyze() per form (morph.bin from HF)
 *   p2_correct.tsv      Corrector.correct() for every bench row (engine default: CAREFUL + sentenceCase, no context)
 *   p2_correct_nosentence.tsv  the same with sentenceCase=false (no sentence.ts), corrections only
 *   p3_inspect.tsv      Corrector.inspect() flags for the same rows (corrections only when they differ from p2)
 *   fixtures/*          small binary fixtures built with the TypeScript encoders (ALX1 decoder test, AMR1/AMR2)
 *   fixtures/dict/*     Zemberek .dict texts + sample-valid/wrong lists (data/morph) for the morphology tests
 * Doubles are written with JavaScript's String(x) (shortest round-trip), so Kotlin's toDouble() gets the same bits.
 */
import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const args = process.argv.slice(2);
function arg(name: string, fallback: string): string {
  const i = args.indexOf(name);
  return i !== -1 && args[i + 1] ? args[i + 1]! : fallback;
}
const toolsDir = dirname(fileURLToPath(import.meta.url));
const keyboardRoot = resolve(toolsDir, "..");
const repo = resolve(arg("--repo", process.cwd()));
const assets = resolve(arg("--assets", join(keyboardRoot, "app/src/main/assets/tinyfix")));
const out = resolve(arg("--out", join(keyboardRoot, "app/src/test/resources/tinyfix/golden")));
mkdirSync(join(out, "fixtures/dict"), { recursive: true });

const load = (rel: string) => import(pathToFileURL(join(repo, rel)).href);
const { Lexicon } = await load("src/lexicon.ts");
const { encodeBinaryLexicon } = await load("src/lexicon-binary.ts");
const { KnownMisspellings } = await load("src/known.ts");
const { TurkishMorphology, MorphPrior } = await load("src/morphology/index.ts");
const { encodeBinaryDictionary } = await load("src/morphology/binary.ts");
const { parseDictionaries } = await load("src/morphology/dictionary.ts");
const { Corrector, CAREFUL, tokenize } = await load("src/corrector.ts");
const { lowerTr } = await load("src/turkish.ts");

const esc = (s: string) => s.replace(/\\/g, "\\\\").replace(/\t/g, "\\t").replace(/\n/g, "\\n").replace(/\r/g, "\\r");
const num = (x: number) => String(x);

// Deterministic PRNG for sampling (mulberry32).
function rng(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
function sample<T>(items: readonly T[], n: number, seed: number): T[] {
  if (items.length <= n) return [...items];
  const copy = [...items];
  const r = rng(seed);
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(r() * (i + 1));
    [copy[i], copy[j]] = [copy[j]!, copy[i]!];
  }
  return copy.slice(0, n).sort();
}

// ---------------------------------------------------------------- bench rows
const BENCH_FILES = [
  "bench/dev/apostrophe.jsonl",
  "bench/dev/ascii_sentence.jsonl",
  "bench/dev/ascii_word.jsonl",
  "bench/dev/clean.jsonl",
  "bench/dev/de_da_join.jsonl",
  "bench/dev/de_da_split.jsonl",
  "bench/dev/ki.jsonl",
  "bench/dev/mi.jsonl",
  "bench/dev/split_join.jsonl",
  "bench/dev/typo.jsonl",
  "bench/conversation/clean.jsonl",
  "bench/handwritten/neon-v1.jsonl",
];
interface Row { file: string; id: string; wrong: string; right: string }
const rows: Row[] = [];
for (const file of BENCH_FILES) {
  for (const line of readFileSync(join(repo, file), "utf8").split("\n")) {
    if (!line.trim()) continue;
    const r = JSON.parse(line);
    rows.push({ file, id: String(r.id), wrong: String(r.wrong), right: String(r.right ?? r.wrong) });
  }
}

// ---------------------------------------------------------------- data
const lexBytes = readFileSync(join(assets, "lexicon.bin"));
const morphBytes = readFileSync(join(assets, "morph.bin"));
const knownText = readFileSync(join(assets, "known.tsv"), "utf8");
const lexicon = Lexicon.fromBinary(new Uint8Array(lexBytes));
const morph = TurkishMorphology.fromBinary(new Uint8Array(morphBytes));
const known = KnownMisspellings.fromTsv(knownText);

// ---------------------------------------------------------------- P1 lexicon
const wordList = (p: string) =>
  readFileSync(join(repo, p), "utf8").split(/\r?\n/).map((l) => l.trim()).filter((l) => l.length > 0);
const sampleValid = wordList("data/morph/sample-valid.txt");
const sampleWrong = wordList("data/morph/sample-wrong.txt");

const benchForms = new Set<string>();
const benchPairs = new Set<string>();
for (const row of rows) {
  for (const text of [row.wrong, row.right]) {
    const words = tokenize(text).filter((t: { isWord: boolean }) => t.isWord).map((t: { text: string }) => lowerTr(t.text));
    for (let i = 0; i < words.length; i++) {
      benchForms.add(words[i]);
      if (i > 0) benchPairs.add(`${words[i - 1]} ${words[i]}`);
    }
  }
}
const extraForms = ["", "a", "ankara'ya", "istanbul'da", "çok", "cok", "değil", "hiçbir", "hiç", "bir", "şey", "de", "da", "ki", "mi",
  "hello123", "test@example", "x".repeat(130), "İstanbul", "ISTANBUL", "ıı", "â", "hükûmet", "kesinlikleyoktur123"];
const lexForms = [...new Set([...extraForms, ...sample([...benchForms].sort(), 12000, 1), ...sampleValid, ...sampleWrong])];
{
  const lines = [
    "# p1 lexicon golden: lexicon.bin " + lexBytes.byteLength + " bytes",
    `#size\t${lexicon.size}`,
    `#pairCount\t${lexicon.pairCount}`,
    "#form\tcount\texactCount\tcapitalShare",
  ];
  for (const f of lexForms) {
    lines.push(`W\t${esc(f)}\t${num(lexicon.count(f))}\t${num(lexicon.exactCount(f))}\t${num(lexicon.capitalShare(f))}`);
  }
  const pairs = sample([...benchPairs].sort(), 8000, 2);
  pairs.push("hiç bir", "bir şey", "ev de", "çok de", "bilinmeyen de");
  for (const p of pairs) {
    const sp = p.indexOf(" ");
    const a = p.slice(0, sp);
    const b = p.slice(sp + 1);
    lines.push(`P\t${esc(a)}\t${esc(b)}\t${num(lexicon.pair(a, b))}`);
  }
  writeFileSync(join(out, "p1_lexicon.tsv"), lines.join("\n") + "\n");
}

// ---------------------------------------------------------------- P1 morphology
function analysesString(form: string): string {
  return morph.analyze(form).map((a: { stem: string; pos: string; morphemes: string[] }) => {
    if (/[;|]/.test(a.stem)) throw new Error(`separator in stem: ${a.stem}`);
    return `${a.stem}|${a.pos}|${a.morphemes.join("+")}`;
  }).join(";");
}
const morphExtra = ["", "İSTANBULDA", "GİDECEKMİŞSİN", "IŞIKLARDAN", "hükûmetten", "hükümetten", "âcizane", "kitâbımı",
  "zeytinyağları", "buzdolabım", "bana", "sana", "diyordum", "yiyeceksin", "birbirimize", "çoğumuzdan", "saatler", "kalbim",
  "düzenlemiyor", "düzenleniyor", "kullandığımda", "evdekiler", "kitabımı", "ağzımızı", "gidecekmişsin", "araştırtmaya",
  "yapamayacaklarımızdan", "seyehat", "herkez", "geldinmi", "Ankara'ya"];
const morphForms = [...new Set([...morphExtra, ...sampleValid, ...sampleWrong,
  ...sample([...benchForms].filter((f) => !f.includes("'")).sort(), 6000, 3)])];
{
  const lines = ["# p1 morphology golden: morph.bin " + morphBytes.byteLength + " bytes; analyses stem|pos|m1+m2 joined by ;",
    "#form\tisWord\tpriorCount\tanalyses"];
  for (const f of morphForms) {
    lines.push(`${esc(f)}\t${morph.isWord(f) ? 1 : 0}\t${num(morph.priorCount(f))}\t${esc(analysesString(f))}`);
  }
  writeFileSync(join(out, "p1_morph.tsv"), lines.join("\n") + "\n");
}

// ---------------------------------------------------------------- P2 / P3 corrector
// TdkaiEngine.check() without context: settingsFor("careful", null) = CAREFUL + contractions false + sentenceCase true.
const settings = { ...CAREFUL, contractions: false, sentenceCase: true };
const corrector = new Corrector(lexicon, settings, known, morph);
{
  const p2 = ["# p2 correct golden: R file id input output / C start end kind margin original replacement",
    "# settings: CAREFUL + contractions=false + sentenceCase=true (pkg default check() without context model)"];
  const p3 = ["# p3 inspect golden: rows in p2 order. R file id / F start end reason original suggestions(|)",
    "# corrections equal p2's unless an X output line follows R, then C lines give inspect()'s own corrections"];
  const started = performance.now();
  for (const row of rows) {
    const c = corrector.correct(row.wrong);
    p2.push(`R\t${row.file}\t${esc(row.id)}\t${esc(row.wrong)}\t${esc(c.text)}`);
    for (const x of c.corrections) {
      p2.push(`C\t${x.start}\t${x.end}\t${x.kind}\t${num(x.margin)}\t${esc(x.original)}\t${esc(x.replacement)}`);
    }
    const i = corrector.inspect(row.wrong);
    p3.push(`R\t${row.file}\t${esc(row.id)}`);
    // inspect() runs the same core pass as correct(); only write its corrections when they differ.
    const same = i.text === c.text && JSON.stringify(i.corrections) === JSON.stringify(c.corrections);
    if (!same) {
      p3.push(`X\t${esc(i.text)}`);
      for (const x of i.corrections) {
        p3.push(`C\t${x.start}\t${x.end}\t${x.kind}\t${num(x.margin)}\t${esc(x.original)}\t${esc(x.replacement)}`);
      }
    }
    for (const f of i.flags) {
      if (f.suggestions.some((s: string) => s.includes("|"))) throw new Error("| in suggestion");
      p3.push(`F\t${f.start}\t${f.end}\t${f.reason}\t${esc(f.original)}\t${esc(f.suggestions.join("|"))}`);
    }
  }
  console.log(`corrector: ${rows.length} rows x (correct + inspect) in ${(performance.now() - started).toFixed(0)} ms`);

  // Same rows with sentenceCase off (sentence.ts not involved), so P2 can reach parity before sentence.ts (P4).
  const plain = new Corrector(lexicon, { ...CAREFUL, contractions: false, sentenceCase: false }, known, morph);
  const p2plain = ["# p2 correct golden, sentenceCase=false: rows in p2_correct.tsv order. R file id / C start end kind margin original replacement",
    "# (output text = input with the C replacements applied; checked by the generator)"];
  for (const row of rows) {
    const c = plain.correct(row.wrong);
    let applied = "";
    let cursor = 0;
    for (const x of c.corrections) {
      applied += row.wrong.slice(cursor, x.start) + x.replacement;
      cursor = x.end;
    }
    applied += row.wrong.slice(cursor);
    if (applied !== c.text) throw new Error(`output is not input + corrections for ${row.file} ${row.id}`);
    p2plain.push(`R\t${row.file}\t${esc(row.id)}`);
    for (const x of c.corrections) {
      p2plain.push(`C\t${x.start}\t${x.end}\t${x.kind}\t${num(x.margin)}\t${esc(x.original)}\t${esc(x.replacement)}`);
    }
  }
  writeFileSync(join(out, "p2_correct_nosentence.tsv"), p2plain.join("\n") + "\n");
  writeFileSync(join(out, "p2_correct.tsv"), p2.join("\n") + "\n");
  writeFileSync(join(out, "p3_inspect.tsv"), p3.join("\n") + "\n");
}

// ---------------------------------------------------------------- fixtures
// lexicon-binary.test.ts input, encoded by the TypeScript encoder.
const alx = encodeBinaryLexicon({
  unigrams: [
    { form: "ankara", count: 50000, capitalized: 49000 },
    { form: "ankara'ya", count: 4000, capitalized: 3900 },
    { form: "bir", count: 2_500_000, capitalized: 10000 },
    { form: "çok", count: 10000, capitalized: 100 },
    { form: "de", count: 500000, capitalized: 1000 },
    { form: "ev", count: 10000, capitalized: 100 },
    { form: "evde", count: 8000, capitalized: 50 },
    { form: "hiç", count: 40000, capitalized: 100 },
    { form: "hiçbir", count: 20772, capitalized: 100 },
    { form: "şey", count: 50000, capitalized: 100 },
    { form: "şöför", count: 17, capitalized: 0 },
    { form: "zeytin", count: 4, capitalized: 2 },
    { form: "a", count: 79, capitalized: 0 },
  ],
  bigrams: [
    { first: "bir", second: "şey", count: 5325, groupBySecond: false },
    { first: "hiç", second: "bir", count: 45, groupBySecond: false },
    { first: "ev", second: "de", count: 10, groupBySecond: true },
    { first: "çok", second: "de", count: 3, groupBySecond: true },
  ],
  bloomTiers: [
    { returnCount: 3, bitsPerItem: 16, words: ["nadirüç", "üçüncüform"] },
    { returnCount: 2, bitsPerItem: 14, words: ["nadiriki", "ikinciform"] },
  ],
  blockSize: 4,
  exactCountMax: 80,
  countBuckets: 256,
  countMaxVal: 3_000_000,
  capMax: 50,
});
writeFileSync(join(out, "fixtures/alx1_test.bin"), alx);
const alxLex = Lexicon.fromBinary(alx);
writeFileSync(join(out, "fixtures/alx1_test.tsv"), [alxLex.toTsv().unigrams, "", alxLex.toTsv().bigrams].join("\n") + "\n");
writeFileSync(join(out, "fixtures/alx1_empty.bin"), encodeBinaryLexicon({ unigrams: [], bigrams: [] }));

const DICTS = ["master-dictionary.dict", "non-tdk.dict", "informal.dict", "proper.dict"];
const dictTexts = DICTS.map((d) => readFileSync(join(repo, "data/morph", d), "utf8"));
for (const f of [...DICTS, "sample-valid.txt", "sample-wrong.txt"]) {
  copyFileSync(join(repo, "data/morph", f), join(out, "fixtures/dict", f));
}
writeFileSync(join(out, "fixtures/amr1_dicts.bin"), encodeBinaryDictionary(parseDictionaries(dictTexts)));
const miniItems = parseDictionaries(["düzenlemek\nkullanmak\ngerek\n"]);
const miniPrior = new MorphPrior({
  lemmaCounts: new Map([["düzenle|Verb", 75000], ["kullan|Verb", 250000], ["gerek|Noun", 5000]]),
  chainProbs: new Map([
    ["Verb|Neg+Prog1+A3sg", 0.002],
    ["Verb|Pass+Verb+Prog1+A3sg", 0.0007],
    ["Verb|PastPart+Noun+A3sg+P1sg+Loc", 0.0005],
  ]),
  bigramProbs: new Map([["^Verb>Neg", 0.08], ["Neg>Prog1", 0.12], ["Prog1>A3sg", 0.45], ["A3sg>$", 0.8]]),
});
const amr2 = encodeBinaryDictionary(miniItems, miniPrior);
writeFileSync(join(out, "fixtures/amr2_mini_prior.bin"), amr2);
const mini = TurkishMorphology.fromBinary(amr2);
writeFileSync(join(out, "fixtures/amr2_mini_prior.tsv"),
  ["düzenlemiyor", "düzenleniyor", "kullandığımda", "duzenblemiyor"].map((w) => `${w}\t${num(mini.priorCount(w))}`).join("\n") + "\n");

console.log(`golden written to ${out}: ${rows.length} bench rows, ${lexForms.length} lexicon forms, ${morphForms.length} morph forms`);
