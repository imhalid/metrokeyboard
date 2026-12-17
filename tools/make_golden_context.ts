/**
 * Phase P5 golden files: the context model (context.onnx run by onnxruntime-node) and the corrector's async pass.
 *
 *   cd /path/to/tinyfix-tr && npm install        (onnxruntime-node is a devDependency there)
 *   node /path/to/keyboard/tools/make_golden_context.ts --onnx /path/to/context.onnx [--repo .] [--assets ...] [--out ...]
 *
 * Settings = TdkaiEngine.check() with a context model: CAREFUL + contractions false + sentenceCase true.
 * Outputs (UTF-8 TSV, fields escaped like make_golden.ts; numbers are JS String(x)):
 *   p5_correct_ctx.tsv   Corrector.correctAsync() for every bench row:
 *       R file id
 *       K nQueries                      one ContextModel.score() call (in call order), then per query:
 *       Q left right candidates features    candidates joined by U+001F, features: 26 numbers joined by ","
 *       S scores                        the float32 scores ORT returned, joined by ","
 *       P seqLen subwords segments      packed subword tensors of the call (only for the first PACKED_CALLS calls)
 *       C start end kind margin original replacement
 *       X output text
 *   p5_inspect_ctx.tsv   Corrector.inspectAsync() for the rows where sync inspect() flags something: same R/K/Q/S/C
 *       lines plus F start end reason original suggestions(|).
 *   p5_subwords.tsv      encodeSubwords(text) for a sample of strings: text ids(,)
 */
import { createRequire } from "node:module";
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const args = process.argv.slice(2);
const arg = (name: string, fallback: string) => {
  const i = args.indexOf(name);
  return i !== -1 && args[i + 1] ? args[i + 1]! : fallback;
};
const keyboardRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const repo = resolve(arg("--repo", process.cwd()));
const assets = resolve(arg("--assets", join(keyboardRoot, "app/src/main/assets/tinyfix")));
const out = resolve(arg("--out", join(keyboardRoot, "app/src/test/resources/tinyfix/golden")));
const onnxPath = resolve(arg("--onnx", join(keyboardRoot, "tools/.cache/context.onnx")));
const PACKED_CALLS = Number(arg("--packed-calls", "600"));

const load = (rel: string) => import(pathToFileURL(join(repo, rel)).href);
const { Lexicon } = await load("src/lexicon.ts");
const { KnownMisspellings } = await load("src/known.ts");
const { TurkishMorphology } = await load("src/morphology/index.ts");
const { Corrector, CAREFUL, tokenize } = await load("src/corrector.ts");
const { ContextModel, encodeSubwords, FEATURE_DIM } = await load("src/context.ts");
const ort = createRequire(join(repo, "package.json"))("onnxruntime-node");

const esc = (s: string) => s.replace(/\\/g, "\\\\").replace(/\t/g, "\\t").replace(/\n/g, "\\n").replace(/\r/g, "\\r");
const num = (x: number) => String(x);

const BENCH_FILES = [
  "bench/dev/apostrophe.jsonl", "bench/dev/ascii_sentence.jsonl", "bench/dev/ascii_word.jsonl", "bench/dev/clean.jsonl",
  "bench/dev/de_da_join.jsonl", "bench/dev/de_da_split.jsonl", "bench/dev/ki.jsonl", "bench/dev/mi.jsonl",
  "bench/dev/split_join.jsonl", "bench/dev/typo.jsonl", "bench/conversation/clean.jsonl", "bench/handwritten/neon-v1.jsonl",
];
interface Row { file: string; id: string; wrong: string }
const rows: Row[] = [];
for (const file of BENCH_FILES) {
  for (const line of readFileSync(join(repo, file), "utf8").split("\n")) {
    if (!line.trim()) continue;
    const r = JSON.parse(line);
    rows.push({ file, id: String(r.id), wrong: String(r.wrong) });
  }
}

const lexicon = Lexicon.fromBinary(new Uint8Array(readFileSync(join(assets, "lexicon.bin"))));
const morph = TurkishMorphology.fromBinary(new Uint8Array(readFileSync(join(assets, "morph.bin"))));
const known = KnownMisspellings.fromTsv(readFileSync(join(assets, "known.tsv"), "utf8"));
const settings = { ...CAREFUL, contractions: false, sentenceCase: true };
const corrector = new Corrector(lexicon, settings, known, morph);

const session = await ort.InferenceSession.create(readFileSync(onnxPath));
let packedOut: string[] | null = null;
let packedLeft = PACKED_CALLS;
let ortRows = 0;
let ortMs = 0;
const run = async (_t: BigInt64Array, _s: BigInt64Array, n: number, features: Float32Array, sub: { subwords: BigInt64Array; subSegments: BigInt64Array; seqLen: number }) => {
  const feeds = {
    subwords: new ort.Tensor("int64", sub.subwords, [n, sub.seqLen]),
    sub_segments: new ort.Tensor("int64", sub.subSegments, [n, sub.seqLen]),
    features: new ort.Tensor("float32", features ?? new Float32Array(n * FEATURE_DIM), [n, FEATURE_DIM]),
  };
  const t0 = performance.now();
  const result = await session.run(feeds);
  ortMs += performance.now() - t0;
  ortRows += n;
  if (packedOut && packedLeft > 0) {
    packedLeft--;
    packedOut.push(`P\t${sub.seqLen}\t${Array.from(sub.subwords, Number).join(",")}\t${Array.from(sub.subSegments, Number).join(",")}`);
  }
  return result["scores"].data as Float32Array;
};
const base = new ContextModel(run, { subwordsOnly: true });
let lines: string[] = [];
const recorder = {
  get supportsNameContext() {
    return base.supportsNameContext;
  },
  async score(queries: { left: string; right: string; candidates: string[]; features?: number[][] }[]) {
    const head = lines.length;
    lines.push(`K\t${queries.length}`);
    packedOut = [];
    const scores: number[][] = await base.score(queries);
    queries.forEach((q, i) => {
      if (q.candidates.some((c) => c.includes("\u001f"))) throw new Error("separator in candidate");
      lines.push(`Q\t${esc(q.left)}\t${esc(q.right)}\t${esc(q.candidates.join("\u001f"))}\t${(q.features ?? []).map((f) => f.map(num).join(",")).join(";")}`);
      lines.push(`S\t${scores[i]!.map(num).join(",")}`);
    });
    lines.push(...packedOut);
    packedOut = null;
    void head;
    return scores;
  },
};

const started = performance.now();
const correctLines = ["# p5 correctAsync golden (CAREFUL + contractions=false + sentenceCase=true, context.onnx via onnxruntime-node)"];
let calls = 0;
for (const row of rows) {
  lines = [`R\t${esc(row.file)}\t${esc(row.id)}`];
  const res = await corrector.correctAsync(row.wrong, recorder);
  for (const c of res.corrections) {
    lines.push(`C\t${c.start}\t${c.end}\t${c.kind}\t${num(c.margin)}\t${esc(c.original)}\t${esc(c.replacement)}`);
  }
  lines.push(`X\t${esc(res.text)}`);
  calls += lines.filter((l) => l.startsWith("K\t")).length;
  correctLines.push(...lines);
}
writeFileSync(join(out, "p5_correct_ctx.tsv"), correctLines.join("\n") + "\n");
console.log(`correctAsync: ${rows.length} rows, ${calls} score calls, ${ortRows} ORT rows in ${(performance.now() - started).toFixed(0)} ms (ORT ${ortMs.toFixed(0)} ms, ${(1000 * ortMs / ortRows).toFixed(0)} us/row)`);

const inspectLines = ["# p5 inspectAsync golden for rows where sync inspect() flags something (same settings)"];
let inspected = 0;
for (const row of rows) {
  if (corrector.inspect(row.wrong).flags.length === 0) continue;
  inspected++;
  lines = [`R\t${esc(row.file)}\t${esc(row.id)}`];
  const res = await corrector.inspectAsync(row.wrong, recorder);
  for (const c of res.corrections) {
    lines.push(`C\t${c.start}\t${c.end}\t${c.kind}\t${num(c.margin)}\t${esc(c.original)}\t${esc(c.replacement)}`);
  }
  for (const f of res.flags) lines.push(`F\t${f.start}\t${f.end}\t${f.reason}\t${esc(f.original)}\t${esc(f.suggestions.join("|"))}`);
  lines.push(`X\t${esc(res.text)}`);
  inspectLines.push(...lines);
}
writeFileSync(join(out, "p5_inspect_ctx.tsv"), inspectLines.join("\n") + "\n");
console.log(`inspectAsync: ${inspected} rows`);

// Subword tokenizer sample: bench sentences, words, odd inputs.
const texts = new Set<string>(["", " ", "Merhaba, dünya!", "İSTANBUL'DA 1923 yılında...", "ABD'li O'Neill", "x’y", "çok güzel’di",
  "e-posta: test@ornek.com", "🙂 emoji ve ünicode ﬁ", "ÂŞIK", "Ankara'ya", "'baştaki", "TÜRKÇE KARAKTER", "a\tb\nc"]);
for (const row of rows.slice(0, 4000)) {
  texts.add(row.wrong);
  for (const t of tokenize(row.wrong)) if (t.isWord) texts.add(t.text);
}
const subLines = ["# p5 encodeSubwords golden: text ids"];
for (const t of texts) subLines.push(`${esc(t)}\t${encodeSubwords(t).join(",")}`);
writeFileSync(join(out, "p5_subwords.tsv"), subLines.join("\n") + "\n");
console.log(`subwords: ${texts.size} texts`);
