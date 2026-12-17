/**
 * Builds the synthetic data bundle of tinyfix-tr pkg/test/inspect.test.ts (buildInspectBundle) with the TypeScript
 * encoders, for the Kotlin port of that test (TurkishAutocorrectTest.inspect*):
 *   fixtures/inspect_lexicon.bin, fixtures/inspect_morph.bin, fixtures/inspect_known.tsv
 *
 * usage (from a tinyfix-tr checkout): node <keyboard>/tools/make_inspect_fixture.ts [--repo .] [--out <golden dir>]
 */
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const args = process.argv.slice(2);
const arg = (name: string, fallback: string) => {
  const i = args.indexOf(name);
  return i !== -1 && args[i + 1] ? args[i + 1]! : fallback;
};
const keyboardRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const repo = resolve(arg("--repo", process.cwd()));
const out = resolve(arg("--out", join(keyboardRoot, "app/src/test/resources/tinyfix/golden")), "fixtures");
mkdirSync(out, { recursive: true });
const load = (rel: string) => import(pathToFileURL(join(repo, rel)).href);
const { encodeBinaryLexicon } = await load("src/lexicon-binary.ts");
const { encodeBinaryDictionary } = await load("src/morphology/binary.ts");
const { parseDictionaries } = await load("src/morphology/dictionary.ts");
const { MorphPrior } = await load("src/morphology/prior.ts");

// Same data as buildInspectBundle() in pkg/test/inspect.test.ts.
const lexicon = encodeBinaryLexicon({
  unigrams: [
    { form: "bugün", count: 8000, capitalized: 100 },
    { form: "çok", count: 10000, capitalized: 100 },
    { form: "metinleri", count: 500, capitalized: 0 },
    { form: "hatalarını", count: 400, capitalized: 0 },
    { form: "düzenlemek", count: 1200, capitalized: 10 },
    { form: "düzenle", count: 120, capitalized: 5 },
    { form: "düzenleniyor", count: 150, capitalized: 0 },
    { form: "bak", count: 800, capitalized: 10 },
    { form: "bka", count: 20, capitalized: 0 },
    { form: "burada", count: 30000, capitalized: 100 },
    { form: "ankara", count: 50000, capitalized: 49000 },
    { form: "ankara'ya", count: 4000, capitalized: 3900 },
    { form: "herkes", count: 3709, capitalized: 50 },
    { form: "geldi", count: 20000, capitalized: 100 },
  ],
  bigrams: [{ first: "bir", second: "şey", count: 5325 }],
});
const morphItems = parseDictionaries([
  "düzenlemek\n",
  "bakmak\n",
  "metin [A:LastVowelDrop]\n",
  "hata\n",
  "burada [P:Adv]\n",
  "bugün [P:Adv]\n",
  "çok [P:Adv]\n",
  "herkes [P:Pron]\n",
  "gelmek [A:Aorist_I]\n",
]);
const prior = new MorphPrior({
  lemmaCounts: new Map([
    ["düzenle|Verb", 75000],
    ["bak|Verb", 50000],
  ]),
  chainProbs: new Map([
    ["Verb|Neg+Prog1+A3sg", 0.002],
    ["Verb|Pass+Verb+Prog1+A3sg", 0.0007],
    ["Verb|Imp+A2sg", 0.02],
  ]),
  bigramProbs: new Map([
    ["^Verb>Neg", 0.08],
    ["Neg>Prog1", 0.12],
    ["Prog1>A3sg", 0.45],
    ["A3sg>$", 0.8],
  ]),
});
writeFileSync(join(out, "inspect_lexicon.bin"), lexicon);
writeFileSync(join(out, "inspect_morph.bin"), encodeBinaryDictionary(morphItems, prior));
writeFileSync(join(out, "inspect_known.tsv"), "herkez\therkes\t0\t3709\tMISSPELLINGS\n");
console.log(`wrote ${out}/inspect_{lexicon.bin,morph.bin,known.tsv}`);
