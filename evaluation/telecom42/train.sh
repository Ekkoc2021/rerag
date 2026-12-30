#!/usr/bin/env bash
# Dedicated read-only inputs. No release or holdout labels are mounted.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c model.sha256
out=$(mktemp -d "$PWD/training.XXXXXXXX")
sudo -n docker run --rm --pull never --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
  --user "$(id -u):$(id -g)" --memory 690m --cpus 1 -v "$PWD/model:/lab/model:ro" \
  -v "$PWD/encoder.py:/lab/encoder.py:ro" -v "$PWD/train.py:/lab/train.py:ro" \
  -v "$PWD/school.json:/lab/school.json:ro" -v "$PWD/school.labels.json:/lab/school.labels.json:ro" \
  -v "$PWD/pages.json:/lab/pages.json:ro" -v "$out:/lab/out" rerag-school:cpu train.py
ln -sfn "$out" current-training
sha256sum "$out/ranker.json"
