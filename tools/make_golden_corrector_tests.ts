/**
 * Re-baselines the lexicon-dependent cases of tinyfix-tr src/corrector.test.ts on the shipped data (HF lexicon.bin,
 * morph.bin, known.tsv): the TypeScript tests use data/work/*.tsv (the full Wikipedia lexicon, not shipped), so the
 * Kotlin port is checked against what the TypeScript engine does on the shipped files instead.
 *
 *   node <keyboard>/tools/make_golden_corrector_tests.ts   (cwd: tinyfix-tr checkout; --repo/--assets/--out optional)
 *
 * Output p2_corrector_cases.tsv: tag autoMarked input want ts
 *   tag: careful (CAREFUL), contractions (CAREFUL + contractions), sentence (CAREFUL + sentenceCase)
 *   want: the expectation in corrector.test.ts; ts: Corrector.correct().text on the shipped data.
 */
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
const load = (rel: string) => import(pathToFileURL(join(repo, rel)).href);
const { Lexicon } = await load("src/lexicon.ts");
const { KnownMisspellings } = await load("src/known.ts");
const { TurkishMorphology } = await load("src/morphology/index.ts");
const { Corrector, CAREFUL } = await load("src/corrector.ts");

const lexicon = Lexicon.fromBinary(new Uint8Array(readFileSync(join(assets, "lexicon.bin"))));
const morph = TurkishMorphology.fromBinary(new Uint8Array(readFileSync(join(assets, "morph.bin"))));
const known = KnownMisspellings.fromTsv(readFileSync(join(assets, "known.tsv"), "utf8"));
const esc = (s: string) => s.replace(/\\/g, "\\\\").replace(/\t/g, "\\t").replace(/\n/g, "\\n").replace(/\r/g, "\\r");

// Case lists are read from corrector.test.ts so they stay in sync with it.
const testSrc = readFileSync(join(repo, "src/corrector.test.ts"), "utf8");
function block(startMarker: string): string {
  const start = testSrc.indexOf(startMarker);
  if (start === -1) throw new Error(`missing ${startMarker}`);
  const end = testSrc.indexOf("\n];", start);
  return testSrc.slice(start, end);
}
const STR = /"(?:[^"\\]|\\.)*"/g;
function pairs(src: string): [string, string][] {
  const result: [string, string][] = [];
  for (const line of src.split("\n")) {
    const strings = line.trim().startsWith("[") ? (line.match(STR) ?? []).map((s) => JSON.parse(s) as string) : [];
    if (strings.length === 2) result.push([strings[0]!, strings[1]!]);
  }
  return result;
}
function singles(src: string): string[] {
  const result: string[] = [];
  for (const line of src.split("\n")) {
    if (line.trim().startsWith("//")) continue;
    for (const s of line.match(STR) ?? []) result.push(JSON.parse(s) as string);
  }
  return result;
}

type Case = { tag: string; autoMarked: [number, number][]; input: string; want: string };
const cases: Case[] = [];
const add = (tag: string, input: string, want: string, autoMarked: [number, number][] = []) => cases.push({ tag, autoMarked, input, want });
for (const [i, w] of pairs(block("const fixes: [string, string][] = ["))) add("careful", i, w);
for (const k of singles(block("const keeps = [").split("\n").slice(1).join("\n"))) add("careful", k, k);
for (const [i, w] of pairs(block("const extraFixes: [string, string][] = ["))) add("careful", i, w);
for (const k of singles(block("const extraKeeps = [").split("\n").slice(1).join("\n"))) add("careful", k, k);
for (const [i, w] of pairs(block("const cases: [string, string][] = ["))) add("sentence", i, w);
// Single tests of corrector.test.ts.
for (const k of ["Burda ne noldu, bilmiyorum.", "Yarın gidecem, sen nerde kaldın?"]) add("careful", k, k);
add("contractions", "Burda ne oldu, bilmiyorum.", "Burada ne oldu, bilmiyorum.");
add("contractions", "Yarın gidecem, sen nerde kaldın?", "Yarın gideceğim, sen nerede kaldın?");
add("contractions", "Bugün noldu?", "Bugün ne oldu?");
add("careful", "Açık deniz boru hatti ", "Açık deniz boru hattı ", [[0, 4]]);
add("careful", "Açık deniz boru hatti ", "Açık deniz boru hatti ");
add("careful", "Yarin gelecekmisin, hic bir sey yok.", "Yarın gelecek misin, hiçbir şey yok.");
add("careful", "bir cok insan geldi", "birçok insan geldi");
add("careful", "Ona yardim ediyor oluyorduk.", "Ona yardım ediyor oluyorduk.");
add("careful", "Ona yardım ediyor oluyorduk.", "Ona yardım ediyor oluyorduk.");
add("careful", "bu cihaz neden duzeltmiyor", "bu cihaz neden düzeltmiyor");

const settingsFor = (tag: string) =>
  tag === "contractions" ? { ...CAREFUL, contractions: true } : tag === "sentence" ? { ...CAREFUL, sentenceCase: true } : CAREFUL;
const lines = ["# corrector.test.ts cases on the shipped data: tag autoMarked input want ts (make_golden_corrector_tests.ts)"];
let same = 0;
for (const c of cases) {
  const corrector = new Corrector(lexicon, settingsFor(c.tag), known, morph);
  const ts = corrector.correct(c.input, { autoMarked: c.autoMarked }).text as string;
  if (ts === c.want) same++;
  lines.push([c.tag, c.autoMarked.map(([a, b]) => `${a}-${b}`).join(","), esc(c.input), esc(c.want), esc(ts)].join("\t"));
}
writeFileSync(join(out, "p2_corrector_cases.tsv"), lines.join("\n") + "\n");
console.log(`${cases.length} cases, ${same} give the corrector.test.ts expectation on the shipped data`);
