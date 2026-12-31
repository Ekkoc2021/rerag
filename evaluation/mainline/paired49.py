"""Stricter live probe on the three frozen status questions through both APIs."""
import json
from run46 import rows, test

for q in rows("blind.jsonl"):
    if q["kind"] == "live":
        for stream in (False,True):
            r=test((q,stream))
            r["ok"]=r["ok"] and "STATUS_" in str(r["steps"]) and r["n"]>len(r["refs"])
            print(json.dumps(r))
