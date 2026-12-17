/**
 * Golden file for the Kotlin port of tinyfix-tr src/sentence.ts, isolated from the corrector:
 * records every applySentenceRules() call Corrector.correct() makes (engine default settings: CAREFUL +
 * contractions=false + sentenceCase=true, no context model) with its input corrections and its output.
 *
 * Run with node (>= 22.18) from a tinyfix-tr checkout (`npm install` first):
 *   node /path/to/keyboard/tools/make_golden_sentence.ts [--repo .] [--assets <assets/tinyfix>] [--out <golden dir>]
 * Writes p4_sentence.tsv: `R file id text`, then `I`/`O` lines `start end kind margin original replacement`
 * (I = core corrections passed in, O = corrections returned). Fields escaped like make_golden.ts.
 */
import { readFileSync, writeFileSync } from "node:fs";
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

const load = (rel: string) => import(pathToFileURL(join(repo, rel)).href);
const { Lexicon } = await load("src/lexicon.ts");
const { KnownMisspellings } = await load("src/known.ts");
const { TurkishMorphology } = await load("src/morphology/index.ts");
const { Corrector, CAREFUL } = await load("src/corrector.ts");

const esc = (s: string) => s.replace(/\\/g, "\\\\").replace(/\t/g, "\\t").replace(/\n/g, "\\n").replace(/\r/g, "\\r");
const num = (x: number) => String(x);

const BENCH_FILES = [
  "bench/dev/apostrophe.jsonl", "bench/dev/ascii_sentence.jsonl", "bench/dev/ascii_word.jsonl", "bench/dev/clean.jsonl",
  "bench/dev/de_da_join.jsonl", "bench/dev/de_da_split.jsonl", "bench/dev/ki.jsonl", "bench/dev/mi.jsonl",
  "bench/dev/split_join.jsonl", "bench/dev/typo.jsonl", "bench/conversation/clean.jsonl", "bench/handwritten/neon-v1.jsonl",
];
const lexicon = Lexicon.fromBinary(new Uint8Array(readFileSync(join(assets, "lexicon.bin"))));
const morph = TurkishMorphology.fromBinary(new Uint8Array(readFileSync(join(assets, "morph.bin"))));
const known = KnownMisspellings.fromTsv(readFileSync(join(assets, "known.tsv"), "utf8"));
const corrector = new Corrector(lexicon, { ...CAREFUL, contractions: false, sentenceCase: true }, known, morph);

type C = { start: number; end: number; kind: string; margin: number; original: string; replacement: string };
const calls: { text: string; input: C[]; output: C[] }[] = [];
const proto = Corrector.prototype as unknown as Record<string, (...a: unknown[]) => C[]>;
const original = proto.withSentenceRules!;
proto.withSentenceRules = function (this: unknown, text: unknown, corrections: unknown, opts: unknown) {
  const input = (corrections as C[]).map((c) => ({ ...c }));
  const output = original.call(this, text, corrections, opts);
  calls.push({ text: text as string, input, output: output.map((c) => ({ ...c })) });
  return output;
};

const line = (tag: string, c: C) => `${tag}\t${c.start}\t${c.end}\t${c.kind}\t${num(c.margin)}\t${esc(c.original)}\t${esc(c.replacement)}`;
const lines = ["# p4 sentence golden: R file id text / I (core corrections in) / O (applySentenceRules out): start end kind margin original replacement"];
for (const file of BENCH_FILES) {
  for (const raw of readFileSync(join(repo, file), "utf8").split("\n")) {
    if (!raw.trim()) continue;
    const r = JSON.parse(raw);
    calls.length = 0;
    corrector.correct(String(r.wrong));
    if (calls.length !== 1) throw new Error(`expected one sentence call for ${file} ${r.id}`);
    const call = calls[0]!;
    lines.push(`R\t${file}\t${esc(String(r.id))}\t${esc(call.text)}`);
    for (const c of call.input) lines.push(line("I", c));
    for (const c of call.output) lines.push(line("O", c));
  }
}
writeFileSync(join(out, "p4_sentence.tsv"), lines.join("\n") + "\n");
console.log(`p4_sentence.tsv: ${lines.length} lines`);
