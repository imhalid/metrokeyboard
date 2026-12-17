#!/usr/bin/env bash
# Downloads the tinyfix-tr data files (lexicon, morphology, known misspellings, context model) from Hugging Face
# at the commit pinned by the tinyfix-tr npm package, checks their sha256 and puts them in app/src/main/assets/tinyfix/.
# context.onnx is not shipped: it goes to tools/.cache/ and tools/convert_context.py turns it into context.tfx +
# ctx_vocab.txt for the pure-Kotlin runner (needs a tinyfix-tr checkout for src/context-vocab.ts: TINYFIX_REPO).
#
# usage: [TINYFIX_REPO=<tinyfix-tr checkout>] tools/fetch_tinyfix_data.sh [--force]
set -euo pipefail

REPO="imhalid/tinyfix-tr"
COMMIT="d1e88233bc0c64e697a996833a21de144d4f1c18"   # pkg/src/data.ts DEFAULT_BASE_URL
BASE="https://huggingface.co/${REPO}/resolve/${COMMIT}"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${ROOT}/app/src/main/assets/tinyfix"
CACHE="${ROOT}/tools/.cache"
mkdir -p "$DEST" "$CACHE"

FORCE=0
[[ "${1:-}" == "--force" ]] && FORCE=1

# file  sha256  bytes
FILES=(
  "lexicon.bin  cfeb4b8c7e195e63875ea8ab8bbfc5afd28c3c9b31072990dd811097630ce670  5587966"
  "morph.bin    72040edbf47168150c2922f022e8b8d90a87e4860e438a24ab0dfe2eacbcccfb  337652"
  "known.tsv    87881d027a20413aff3b25674ac16bed642e17326610611d8d7ad311da4c4dc6  353276"
  "context.onnx fb9732a4b9904ce701df0ffdb67e362904387d045457736459f43b4af931a261  3016774"
)

sha() { sha256sum "$1" | cut -d' ' -f1; }

for entry in "${FILES[@]}"; do
  read -r name want size <<<"$entry"
  out="${DEST}/${name}"
  [[ "$name" == *.onnx ]] && out="${CACHE}/${name}"
  if [[ $FORCE -eq 0 && -f "$out" && "$(sha "$out")" == "$want" ]]; then
    echo "ok    ${name} (cached)"
    continue
  fi
  tmp="$(mktemp "$(dirname "$out")/.${name}.XXXXXX")"
  echo "fetch ${name} (${size} bytes)"
  curl -fL --retry 3 -sS -o "$tmp" "${BASE}/${name}"
  got="$(sha "$tmp")"
  if [[ "$got" != "$want" ]]; then
    rm -f "$tmp"
    echo "sha256 mismatch for ${name}: got ${got}, want ${want}" >&2
    exit 1
  fi
  mv "$tmp" "$out"
  chmod 644 "$out"
  echo "ok    ${name}"
done

# context.onnx -> context.tfx + ctx_vocab.txt (deterministic; the sha256s pin the converter output).
TFX_SHA="7784dbaf17b1d0cda8eb62091162e4193422c57d345a2b46c207f00fcb936db6"
VOCAB_SHA="521e151d587387a9a6d2fe2a95bfa06506b793dcd4eab3f326dd55db49808d83"
if [[ $FORCE -eq 0 && -f "${DEST}/context.tfx" && "$(sha "${DEST}/context.tfx")" == "$TFX_SHA" &&
      -f "${DEST}/ctx_vocab.txt" && "$(sha "${DEST}/ctx_vocab.txt")" == "$VOCAB_SHA" ]]; then
  echo "ok    context.tfx, ctx_vocab.txt (cached)"
  exit 0
fi
if [[ -z "${TINYFIX_REPO:-}" || ! -f "${TINYFIX_REPO}/src/context-vocab.ts" ]]; then
  echo "set TINYFIX_REPO to a tinyfix-tr checkout (src/context-vocab.ts) to build context.tfx" >&2
  exit 1
fi
python3 "${ROOT}/tools/convert_context.py" --onnx "${CACHE}/context.onnx" --vocab "${TINYFIX_REPO}/src/context-vocab.ts" --out "$DEST"
[[ "$(sha "${DEST}/context.tfx")" == "$TFX_SHA" ]] || echo "warning: context.tfx differs from the pinned build" >&2
[[ "$(sha "${DEST}/ctx_vocab.txt")" == "$VOCAB_SHA" ]] || echo "warning: ctx_vocab.txt differs from the pinned build" >&2
echo "ok    context.tfx, ctx_vocab.txt"
