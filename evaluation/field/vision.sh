#!/usr/bin/env bash
set -euo pipefail
set -o noclobber
mkdir -p records
mkdir records/topology
dir="$PWD/records/topology"
# Only this freshly created output directory is writable by the unprivileged renderer.
chown 65534:65534 "$dir"
opts=(--pull never --rm --network none --memory=400m --cpus=1)
docker run "${opts[@]}" -v "$PWD/diagrams.py:/lab/diagrams.py:ro" \
 -v "/usr/share/fonts/opentype/noto:/fonts:ro" -v "$dir:/output" rerag-school:cpu diagrams.py
for page in "$dir"/p*.png; do
    docker run "${opts[@]}" -v "$dir:/pages:ro" --entrypoint tesseract rerag-parser:lab \
        "/pages/$(basename "$page")" stdout -l eng --psm 11 -c tessedit_char_whitelist=0123456789 tsv > "${page%.png}.tsv"
done
# Reuse the original six pages for the foreground-only pass.
for page in "$dir"/p*.png; do
    docker run "${opts[@]}" -v "$dir:/pages:ro" -v "$PWD/topology.py:/lab/topology.py:ro" \
       rerag-school:cpu topology.py "/pages/$(basename "$page")" | \
    docker run -i "${opts[@]}" --entrypoint tesseract rerag-parser:lab \
       stdin stdout -l eng --psm 11 -c tessedit_char_whitelist=0123456789 tsv > "${page%.png}.clean"
done
docker run "${opts[@]}" -v "$dir:/pages:ro" -v "$PWD/topology.py:/lab/topology.py:ro" \
   rerag-school:cpu topology.py > records/stage35.jsonl
