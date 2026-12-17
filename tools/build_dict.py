#!/usr/bin/env python3
"""Builds the keyboard word lists from FrequencyWords (hermitdave/FrequencyWords, CC-BY-SA-4.0).

usage: python3 tools/build_dict.py <en_50k.txt> <tr_50k.txt> <out_dir>

Output format (UTF-8): one "word<TAB>count" per line, sorted by count descending.
Words are lowercased with the language's own rules and filtered to letters (plus an
apostrophe inside English contractions).
"""
import re
import sys

LETTERS = {
    "en": re.compile(r"^[a-z]+('[a-z]+)?$"),
    "tr": re.compile(r"^[a-zçğıöşüâîû]+$"),
}
# single-letter words that are real words
SINGLE = {"en": {"a", "i"}, "tr": {"o", "a", "e"}}
# a few subtitle artefacts we never want to suggest
BLOCK = {"en": {"s", "t", "d", "ll", "m", "re", "ve"}, "tr": set()}


EN_TOP = set()

# The source tokenizer split contractions ("don't" -> "don" + "t"). Rebuild the common ones and
# drop the apostrophe-less misspellings so autocorrect can fix "dont" -> "don't".
NEGATIONS = ["don", "didn", "doesn", "isn", "wasn", "aren", "weren", "haven", "hasn", "hadn",
             "wouldn", "couldn", "shouldn", "mustn", "needn", "ain"]
PRONOUN = {
    "m": ["i"],
    "re": ["you", "we", "they", "what", "who", "there"],
    "s": ["it", "that", "he", "she", "what", "there", "here", "who", "let", "where", "how"],
    "ll": ["i", "you", "we", "they", "he", "she", "it", "that", "there"],
    "ve": ["i", "you", "we", "they", "could", "would", "should", "might", "must", "who"],
    "d": ["i", "you", "he", "she", "we", "they", "it", "that", "who"],
}
MISSPELT = {"dont", "didnt", "doesnt", "isnt", "wasnt", "arent", "werent", "havent", "hasnt", "hadnt",
            "wouldnt", "couldnt", "shouldnt", "aint", "youre", "theyre", "thats", "whats", "ive", "im",
            "hes", "shes", "theres", "youll", "youve", "weve", "theyve", "theyll", "itll", "wholl",
            "heres", "wheres", "hows", "youd", "theyd", "shouldve", "wouldve", "couldve"}


def add_contractions(seen: dict) -> None:
    for base in NEGATIONS:
        c = seen.get(base, 0)
        if c:
            seen[base + "'t"] = c
            seen[base] = max(1, c // 200)  # "don" the name/verb is rare
    for w, c in (("can't", seen.get("can", 0) // 6), ("won't", seen.get("won", 0) // 2),
                 ("shan't", 2000)):
        if c:
            seen[w] = c
    for suffix, bases in PRONOUN.items():
        for i, b in enumerate(bases):
            c = seen.get(b, 0)
            if c:
                seen[f"{b}'{suffix}"] = max(1, c // (3 + 2 * i))
    for w in MISSPELT:
        seen.pop(w, None)


REAL_I_WORDS = {"wail", "doily", "fiat", "bali", "ali", "cali", "pius", "heil", "tali", "pai", "gai",
                "feli", "vai", "ciara", "giri"}


def drop_ocr_noise(seen: dict) -> None:
    """Subtitle OCR often reads "l" as "i" or "I": "wouid", "couid", "shouid", "ioved".
    Drop a word when swapping its i's for l's gives a far more frequent word."""
    for w in list(seen):
        if "i" not in w:
            continue
        c = seen[w]
        variants = {w.replace("i", "l")}
        for k, ch in enumerate(w):
            if ch == "i":
                variants.add(w[:k] + "l" + w[k + 1:])
        if w in REAL_I_WORDS:
            continue
        if any(seen.get(v, 0) > 40 * c for v in variants if v != w):
            del seen[w]


def drop_ocr_noise_tr(seen: dict) -> None:
    """Turkish subtitles have the same OCR slip, with "ı" as well: "nasıi", "değii", "öyie"."""
    for w in list(seen):
        c = seen[w]
        for k, ch in enumerate(w):
            if ch in "iı" and seen.get(w[:k] + "l" + w[k + 1:], 0) > 40 * c:
                del seen[w]
                break


# real words that look like a cut-off longer word
REAL_PREFIX_WORDS = {"nigh", "matte", "deva", "pleas", "taki", "bast", "milli", "cert"}


def drop_truncations(seen: dict) -> None:
    """Subtitle lines are cut mid-word ("tomo", "beca", "abou", "nası", "deği"). These fragments
    would show up as words and stop the keyboard from completing them, so drop a fragment
    of 4+ letters when a word it starts is over 300x as frequent."""
    words = sorted(seen)
    for i, w in enumerate(words):
        if len(w) < 4 or w in REAL_PREFIX_WORDS:
            continue
        c = seen[w]
        j = i + 1
        while j < len(words) and words[j].startswith(w):
            if seen[words[j]] > 300 * c:
                del seen[w]
                break
            j += 1


TR_JOINED_FIRST = {"bu", "şu", "ne", "bir", "her", "hiç"}
TR_JOINED_SECOND = {"kadar", "zaman", "daha", "şey", "yer", "biri", "türlü"}
TR_QUESTION = ("mi", "mı", "mu", "mü")


def drop_joined_tr(seen: dict) -> None:
    """Words that must be written apart but appear glued in subtitles: "değilmi", "bukadar"."""
    for w in list(seen):
        c = seen[w]
        for k in range(2, len(w) - 1):
            a, b = w[:k], w[k:]
            if a not in seen or b not in seen or c * 500 >= min(seen[a], seen[b]):
                continue
            if b in TR_QUESTION or (a in TR_JOINED_FIRST and b in TR_JOINED_SECOND):
                del seen[w]
                break


def clean(lang: str, seen: dict) -> None:
    if lang == "tr":
        drop_ocr_noise_tr(seen)
        drop_joined_tr(seen)
    drop_truncations(seen)


def tr_lower(s: str) -> str:
    return s.replace("I", "ı").replace("İ", "i").lower()


def build(lang: str, src: str, dst: str, limit: int) -> None:
    rx = LETTERS[lang]
    seen = {}
    with open(src, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) != 2:
                continue
            w, c = parts[0], int(parts[1])
            w = tr_lower(w) if lang == "tr" else w.lower()
            if not rx.match(w) or len(w) > 24:
                continue
            if len(w) == 1 and w not in SINGLE[lang]:
                continue
            if w in BLOCK[lang]:
                continue
            seen[w] = seen.get(w, 0) + c
    if lang == "en":
        add_contractions(seen)
        drop_ocr_noise(seen)
    if lang == "tr" and EN_TOP:
        # subtitle lists contain untranslated English lines; drop rare ASCII words that are common English
        ranked = sorted(seen.items(), key=lambda kv: -kv[1])
        for rank, (w, _) in enumerate(ranked):
            if rank > 400 and w in EN_TOP and w.isascii():
                del seen[w]
    clean(lang, seen)
    items = sorted(seen.items(), key=lambda kv: -kv[1])[:limit]
    with open(dst, "w", encoding="utf-8") as out:
        for w, c in items:
            out.write(f"{w}\t{c}\n")
    print(lang, len(items), "words ->", dst)


def refilter(path: str, lang: str) -> None:
    """Apply the clean-up rules to an already built list (word<TAB>count)."""
    seen = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            w, c = line.rstrip("\n").split("\t")
            seen[w] = int(c)
    before = len(seen)
    clean(lang, seen)
    with open(path, "w", encoding="utf-8") as out:
        for w, c in sorted(seen.items(), key=lambda kv: -kv[1]):
            out.write(f"{w}\t{c}\n")
    print(lang, before, "->", len(seen), "words", path)


if __name__ == "__main__":
    if sys.argv[1] == "--refilter":
        # build_dict.py --refilter app/src/main/assets/dict
        refilter(f"{sys.argv[2]}/en.txt", "en")
        refilter(f"{sys.argv[2]}/tr.txt", "tr")
        sys.exit(0)
    en, tr, out = sys.argv[1], sys.argv[2], sys.argv[3]
    build("en", en, f"{out}/en.txt", 50000)
    with open(f"{out}/en.txt", encoding="utf-8") as f:
        EN_TOP.update(line.split("\t")[0] for _, line in zip(range(3000), f))
    build("tr", tr, f"{out}/tr.txt", 50000)
