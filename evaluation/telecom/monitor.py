"""Measure the ES-only profile after at least one 30-second scheduler interval."""

import argparse
import subprocess
import time

from lab import archive, call, emit
from live import isolated, stamp

cli = argparse.ArgumentParser()
cli.add_argument("label", choices=["without", "fixed"])
label = cli.parse_args().label
jar = isolated()
time.sleep(36)
if isolated() != jar:
    raise ValueError("Unexpected restart")


def count(sql):
    return subprocess.check_output(
        [
            "docker",
            "exec",
            "rerag-telecom27-pg",
            "psql",
            "-U",
            "rerag_demo",
            "-d",
            "rerag_demo",
            "-tA",
            "-c",
            sql,
        ],
        text=True,
    ).strip()


logs = subprocess.check_output(
    ["docker", "logs", "rerag-telecom27-app"], stderr=subprocess.STDOUT, text=True
)
with archive("telecom27-monitor-" + label) as f:
    d = {
        "profile": label,
        "main": stamp(),
        "jar": jar,
        "waitSeconds": 36,
        "vectorTable": count("select to_regclass('vector_release') is not null") == "t",
        "pulses": int(count("select count(*) from quality_pulse")),
        "scheduledFailures": logs.count("Unexpected error occurred in scheduled task"),
        "vectorSelectFailed": "select exists(select 1 from vector_release" in logs,
        "missingTable": 'relation "vector_release" does not exist' in logs,
        "platformStatus": call("platform/status", port=18089)[0],
    }
    print(d)
    emit(f, **d)
