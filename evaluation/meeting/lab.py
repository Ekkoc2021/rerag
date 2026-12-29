"""Small, credential-local HTTP client for the Docker trial. Never records request headers."""

import base64
import json
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener


def call(
    path,
    body=None,
    actor="curator",
    *,
    backend=None,
    port=18080,
    method=None,
    timeout=155,
):
    if port not in (18080, 18082, 18081, 18089):
        raise ValueError(port)
    lines = Path("/etc/rerag/demo/lab.users").read_text().splitlines()
    keys = dict(line.split("=", 1) for line in lines if "=" in line)
    headers = {
        "X-User-Id": actor,
        "Authorization": "Bearer " + keys[actor],
        "Content-Type": "application/json",
    }
    if backend:
        headers.update({"X-Rerag-Strategy": "RERAG", "X-Rerag-Backend": backend})
    url = f"http://127.0.0.1:{port}/api/v1/{path}"
    req = Request(
        url,
        json.dumps(body).encode() if body is not None else None,
        headers,
        method=method,
    )
    start = time.monotonic()
    try:
        with build_opener(ProxyHandler({})).open(req, timeout=timeout) as reply:
            status = reply.status
            raw = reply.read()
            result = json.loads(raw) if raw else {}
    except HTTPError as e:
        status, result = e.code, {}
    except (TimeoutError, OSError, ValueError):
        status, result = 0, {}
    return status, result, round((time.monotonic() - start) * 1000, 2)


def need(*args, **options):
    status, r, _ = call(*args, **options)
    if status not in range(200, 300):
        raise RuntimeError(args[0], status)
    return r


def binary(path):
    return {
        "filename": Path(path).name,
        "contentBase64": base64.b64encode(Path(path).read_bytes()).decode(),
    }


def stamp():
    q = need("quality")
    return {"pipeline": q["pipeline"], "epoch": q["epoch"]}


def archive(name):
    return (Path("records") / (name + ".jsonl")).open("x", encoding="utf8")


def emit(file, **fields):
    print(
        json.dumps(fields, ensure_ascii=False, separators=(",", ":")),
        file=file,
        flush=True,
    )
