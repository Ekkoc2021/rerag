"""One-time developer data copy on the lab host. Do not copy pilot credentials to Windows."""

import base64
import hashlib
import json
import os
import re
import secrets
import subprocess
import sys
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

ROOT = Path("/opt/rerag-local")
OWNER = "rerag.desktop"
PG = "rerag-local-pg"
ROLE = "rerag_desktop"
SOURCE = "rerag-demo-evidence-v1"
INDEX = "rerag-local-evidence-v1"


def docker(*args, data=None):
    return (
        subprocess.run(["docker", *args], input=data, capture_output=True, check=True)
        .stdout.decode()
        .strip()
    )


def exists(name):
    return bool(docker("ps", "-aq", "--filter", "name=^/" + name + "$"))


def container(name, image_from, port, *args, command=()):
    if exists(name):
        if (
            docker("inspect", "-f", '{{index .Config.Labels "rerag.desktop"}}', name)
            != "1"
        ):
            raise RuntimeError(f"Name already in use: {name}")
        docker("start", name)
        return
    image = docker("inspect", "-f", "{{.Image}}", image_from)
    docker(
        "run",
        "-d",
        "--name",
        name,
        "--label",
        OWNER + "=1",
        "--network",
        "rerag-local",
        "--restart",
        "unless-stopped",
        "-p",
        "127.0.0.1:" + port,
        *args,
        image,
        *command,
    )


def secret(name, value):
    path = ROOT / name
    if path.exists():
        if value and path.read_text() != value:
            raise RuntimeError(
                "Existing desktop credentials differ; keep the original local profile."
            )
    else:
        path.write_text(value or secrets.token_hex(32))
        # Mounted read-only by the non-root container. Parent is root-only.
        path.chmod(0o444)
    return f"{path}:/run/secrets/{name}:ro"


def database(key):
    primary = None
    for suffix in ("a", "b"):
        candidate = "rerag40-pg-" + suffix
        if (
            docker("inspect", "-f", '{{index .Config.Labels "rerag.stage"}}', candidate)
            != "ha40"
        ):
            raise RuntimeError("Unexpected source container")
        if (
            docker(
                "exec",
                candidate,
                "psql",
                "-XAt",
                "-U",
                "rerag_demo",
                "-d",
                "rerag_demo",
                "-c",
                "select pg_is_in_recovery()",
            )
            == "f"
        ):
            if primary is not None:
                raise RuntimeError("Ambiguous source")
            primary = candidate
    if not primary:
        raise RuntimeError("No source primary")
    container(
        PG,
        primary,
        "15441:5432",
        "--memory=512m",
        "-e",
        "POSTGRES_PASSWORD_FILE=/run/secrets/root.pg",
        "-v",
        secret("root.pg", None),
        "-v",
        "rerag_local_data:/var/lib/postgresql/data",
    )
    for _ in range(50):
        if (
            subprocess.run(
                [
                    "docker",
                    "exec",
                    PG,
                    "pg_isready",
                    "-h",
                    "127.0.0.1",
                    "-U",
                    "postgres",
                ],
                check=False,
                capture_output=True,
            ).returncode
            == 0
        ):
            break
        time.sleep(1)
    else:
        raise RuntimeError("Local PostgreSQL not ready")
    psql = ["exec", "-i", PG, "psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U"]
    if not docker(
        *psql, "postgres", "-c", "select 1 from pg_roles where rolname='rerag_dev'"
    ):
        docker(
            *psql,
            "postgres",
            data=f"CREATE ROLE rerag_dev LOGIN PASSWORD '{key}';".encode(),
        )
    if not docker(
        *psql, "postgres", "-c", "select 1 from pg_database where datname='rerag_local'"
    ):
        docker(*psql, "postgres", data=b"CREATE DATABASE rerag_local OWNER rerag_dev;")
    target = [*psql, "rerag_dev", "-d", "rerag_local"]
    if not docker(*target, "-c", "select to_regclass('public.lab_run')"):
        dump = subprocess.check_output(
            [
                "docker",
                "exec",
                primary,
                "pg_dump",
                "-U",
                "rerag_demo",
                "-d",
                "rerag_demo",
                "--no-owner",
                "--no-privileges",
            ],
            stderr=subprocess.DEVNULL,
        )
        docker(*target, "-1", "-f", "-", data=dump)
    print("PostgreSQL ready", flush=True)


def search(key):
    basic = base64.b64encode(
        ("elastic:" + Path("/etc/rerag/demo/es_admin").read_text().strip()).encode()
    ).decode()
    opener = build_opener(ProxyHandler({}))

    def request(method, path, body=None):
        req = Request(
            "http://127.0.0.1:19201/" + path,
            None if body is None else json.dumps(body).encode(),
            {"Authorization": "Basic " + basic, "Content-Type": "application/json"},
            method=method,
        )
        try:
            with opener.open(req, timeout=120) as response:
                return json.load(response)
        except HTTPError as e:
            if e.code == 404 and method == "GET":
                return None
            raise RuntimeError(f"ES {method} {path} returned {e.code}") from None

    state = ROOT / "copy-created"
    if not state.exists():
        if any(
            request("GET", path)
            for path in (INDEX, "_security/role/" + ROLE, "_security/user/" + ROLE)
        ):
            raise RuntimeError("Desktop index or identity already exists")
        state.touch()
    if not request("GET", INDEX):
        old = request("GET", SOURCE)[SOURCE]
        settings = old["settings"]["index"]
        request(
            "PUT",
            INDEX,
            {
                "mappings": old["mappings"],
                "settings": {
                    "number_of_replicas": 0,
                    **{
                        k: settings[k]
                        for k in ("analysis", "similarity")
                        if k in settings
                    },
                },
            },
        )
    if not (ROOT / "indexed").exists():
        result = request(
            "POST",
            "_reindex?refresh=true",
            {
                "conflicts": "proceed",
                "source": {"index": SOURCE},
                "dest": {"index": INDEX, "op_type": "create"},
            },
        )
        if (
            result["failures"]
            or result["timed_out"]
            or request("GET", SOURCE + "/_count")["count"]
            != request("GET", INDEX + "/_count")["count"]
        ):
            raise RuntimeError("Incomplete ES copy")
        (ROOT / "indexed").touch()
    request(
        "PUT",
        "_security/role/" + ROLE,
        {"indices": [{"names": [INDEX], "privileges": ["read", "write", "manage"]}]},
    )
    request("PUT", "_security/user/" + ROLE, {"password": key, "roles": [ROLE]})
    print(
        "ES developer index ready:",
        request("GET", INDEX + "/_count")["count"],
        flush=True,
    )


def main():
    os.umask(0o077)
    keys = json.load(sys.stdin)
    if set(keys) != {"pg", "es", "parser", "cache"} or not all(
        re.fullmatch("[0-9a-f]{64}", k) for k in keys.values()
    ):
        raise ValueError("Invalid developer setup")
    ROOT.mkdir(mode=0o700, exist_ok=True)
    if ROOT.is_symlink() or ROOT.stat().st_uid != 0 or ROOT.stat().st_mode & 0o077:
        raise RuntimeError("Unsafe directory")
    if not docker("network", "ls", "-q", "--filter", "name=^rerag-local$"):
        docker("network", "create", "--label", OWNER + "=1", "rerag-local")
    stamp = ROOT / "owner"
    owner = hashlib.sha256(keys["pg"].encode()).hexdigest()
    if stamp.exists() and stamp.read_text() != owner:
        raise RuntimeError("This lab already has a different developer setup")
    stamp.write_text(owner)
    database(keys["pg"])
    search(keys["es"])
    container(
        "rerag-local-parser",
        "rerag-demo-parser-1",
        "15442:8081",
        "--memory=512m",
        "-v",
        secret("lab.parser.token", keys["parser"]),
    )
    config = (
        "requirepass "
        + keys["cache"]
        + '\nsave ""\nmaxmemory 96mb\nmaxmemory-policy allkeys-lru\n'
    )
    container(
        "rerag-local-cache",
        "rerag-demo-cache-1",
        "15443:6379",
        "--memory=180m",
        "-v",
        secret("redis.conf", config),
        command=("redis-server", "/run/secrets/redis.conf"),
    )
    print("Developer dependencies ready")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as exc:
        sys.exit(
            f"Docker operation {exc.cmd[1]} failed ({exc.returncode}); no existing data removed."
        )
