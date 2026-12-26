"""Run as the deployment administrator on the ReRAG host. No secrets on stdout."""

import base64
import json
import os
import secrets
import subprocess
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

ROOT = Path("/etc/rerag/demo")


def write_secret(name, value, uid=10001):
    path = ROOT / name
    with path.open("x", encoding="ascii") as f:
        f.write(value + "\n")
    os.chown(path, uid, uid)
    path.chmod(0o400)


def main():
    os.umask(0o077)
    if not (ROOT / "blue.pg").exists():
        write_secret("blue.pg", secrets.token_hex(32))
    if not (ROOT / "blue.users").exists():
        write_secret(
            "blue.users",
            "\n".join(
                f"{actor}={secrets.token_hex(32)}"
                for actor in ("learner", "curator", "editor", "approver", "auditor", "trainee")
            ),
        )
    if not (ROOT / "blue.es").exists():
        role = {
            "name": "rerag-blue",
            "role_descriptors": {
                "blue": {
                    "cluster": [],
                    "indices": [{"names": ["rerag-blue-evidence-*"], "privileges": ["all"]}],
                }
            },
        }
        auth = base64.b64encode(
            ("elastic:" + (ROOT / "es_admin").read_text().strip()).encode()
        ).decode()
        req = Request(
            "http://127.0.0.1:19201/_security/api_key",
            json.dumps(role).encode(),
            headers={"Authorization": "Basic " + auth, "Content-Type": "application/json"},
        )
        with build_opener(ProxyHandler({})).open(req, timeout=15) as reply:
            write_secret("blue.es", json.load(reply)["encoded"])
    if not (ROOT / "edge.key").exists():
        subprocess.run(
            [
                "openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:3072",
                "-nodes",
                "-days",
                "90",
                "-keyout",
                str(ROOT / "edge.key"),
                "-out",
                str(ROOT / "edge.crt"),
                "-subj",
                "/CN=localhost",
                "-addext",
                "subjectAltName=DNS:localhost,IP:127.0.0.1",
            ],
            check=True,
            stderr=subprocess.DEVNULL,
        )
    print("edge materials provisioned")


if __name__ == "__main__":
    main()
