/**
 * Golden file for the Kotlin port of tinyfix-tr src/morphology/fuzzy.ts (morphology/Fuzzy.kt).
 *
 * Run with node (>= 22.18) from a tinyfix-tr checkout, like tools/make_golden.ts:
 *   cd /path/to/tinyfix-tr && node /path/to/metrokeyboard/tools/make_golden_fuzzy.ts [--repo .] [--assets ...] [--out ...]
 *
 * Writes p2_fuzzy.tsv (fields escaped with \\ \t \n \r; numbers are JS String(x)):
 *   F  maxEdits  maxResults  form  word,foldedEdits,editCost|word,...   full ordered TurkishMorphology.fuzzySearch() output
 *   E  typed  cand  cost                                              turkishEditCost()
 * Forms: every lowercase bench word token (wrong side) with lexicon count 0, length >= 8 and morph.isWord false (the
 * corrector's sync call site, fuzzySearch(w, 1, 15)), plus a seeded sample of bench tokens of length 4-28 with
 * (1, 15), (1, 30) and, for a subset, (2, 40) (P3 call sites).
 */
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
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
mkdirSync(out, { recursive: true });

const load = (rel: string) => import(pathToFileURL(join(repo, rel)).href);
const { Lexicon } = await load("src/lexicon.ts");
const { TurkishMorphology, turkishEditCost } = await load("src/morphology/index.ts");
const { tokenize } = await load("src/corrector.ts");
const { lowerTr } = await load("src/turkish.ts");

const esc = (s: string) => s.replace(/\\/g, "\\\\").replace(/\t/g, "\\t").replace(/\n/g, "\\n").replace(/\r/g, "\\r");
const num = (x: number) => String(x);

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

const BENCH_FILES = [
  "bench/dev/apostrophe.jsonl", "bench/dev/ascii_sentence.jsonl", "bench/dev/ascii_word.jsonl", "bench/dev/clean.jsonl",
  "bench/dev/de_da_join.jsonl", "bench/dev/de_da_split.jsonl", "bench/dev/ki.jsonl", "bench/dev/mi.jsonl",
  "bench/dev/split_join.jsonl", "bench/dev/typo.jsonl", "bench/conversation/clean.jsonl", "bench/handwritten/neon-v1.jsonl",
];
const lexicon = Lexicon.fromBinary(new Uint8Array(readFileSync(join(assets, "lexicon.bin"))));
const morph = TurkishMorphology.fromBinary(new Uint8Array(readFileSync(join(assets, "morph.bin"))));

const callSite = new Set<string>();
const others = new Set<string>();
for (const file of BENCH_FILES) {
  for (const line of readFileSync(join(repo, file), "utf8").split("\n")) {
    if (!line.trim()) continue;
    const r = JSON.parse(line);
    for (const text of [String(r.wrong), String(r.right ?? r.wrong)]) {
      for (const t of tokenize(text)) {
        if (!t.isWord) continue;
        const w = lowerTr(t.text);
        if (text === String(r.wrong) && t.text === w && w.length >= 8 && lexicon.count(w) === 0 && !morph.isWord(w)) {
          callSite.add(w);
        } else if (w.length >= 4 && w.length <= 28) {
          others.add(w);
        }
      }
    }
  }
}
const site = [...callSite].sort();
const sampled = sample([...others].sort(), 1500, 7);
const two = sample(sampled, 300, 8);
const lines = [`# p2 fuzzy golden: ${site.length} call-site forms, ${sampled.length} sampled forms, ${two.length} with maxEdits 2`];
const fmt = (form: string, maxEdits: number, maxResults: number) => {
  const res = morph.fuzzySearch(form, maxEdits, maxResults) as { word: string; foldedEdits: number; editCost: number }[];
  lines.push(`F\t${maxEdits}\t${maxResults}\t${esc(form)}\t${res.map((c) => `${esc(c.word)},${num(c.foldedEdits)},${num(c.editCost)}`).join("|")}`);
  return res;
};
const t0 = performance.now();
let calls = 0;
const pairs: [string, string][] = [];
for (const f of site) { const r = fmt(f, 1, 15); calls++; for (const c of r.slice(0, 3)) pairs.push([f, c.word]); }
for (const f of sampled) { fmt(f, 1, 15); fmt(f, 1, 30); calls += 2; }
for (const f of two) { const r = fmt(f, 2, 40); calls++; for (const c of r.slice(0, 2)) pairs.push([f, c.word]); }
const ms = performance.now() - t0;
const r = rng(9);
const pool = [...others].sort();
for (let i = 0; i < 2000; i++) {
  const a = pool[Math.floor(r() * pool.length)]!;
  const b = pool[Math.floor(r() * pool.length)]!;
  pairs.push([a, b]);
}
pairs.push(["", "abc"], ["abc", ""], ["aynı", "aynı"], ["duzenblemiyor", "düzenlemiyor"], ["kullandğımda", "kullandığımda"], ["Iyi", "iyi"], ["ıyi", "iyi"]);
for (const [a, b] of pairs) lines.push(`E\t${esc(a)}\t${esc(b)}\t${num(turkishEditCost(a, b))}`);
writeFileSync(join(out, "p2_fuzzy.tsv"), lines.join("\n") + "\n");
console.log(`p2_fuzzy.tsv: ${calls} fuzzySearch calls (${(ms / calls).toFixed(3)} ms/call incl. cache misses), ${pairs.length} edit costs`);
