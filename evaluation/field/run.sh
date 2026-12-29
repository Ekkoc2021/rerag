#!/usr/bin/env bash
# Run in a dedicated directory containing only these fixtures and their outputs.
set -euo pipefail
case "${1:-}" in
  30) file=search.py ;;
  33) file=learn.py ;;
  36) file=unseal.py ;;
  *) exit 2 ;;
esac
sha256sum -c model.sha256 >&2
mkdir -p records
set -o noclobber
docker run --pull never --rm --network none --memory=720m --cpus 1 --read-only \
    -v "$PWD:/lab:ro" rerag-school:cpu "$file" > "records/stage$1.jsonl"
