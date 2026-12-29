"""Sample the existing approved agent and semantic judge separately from trial arms."""

from time import sleep
from uuid import uuid4

from lab import archive, emit, need


def run(key, prefix="s24-"):
    quality = need("quality")
    dataset = next(d for d in quality["datasets"] if d["key"] == key)
    with archive(prefix + "judge-" + key) as f:
        job = need(
            "quality/runs",
            {
                "dataset": dataset["id"],
                "candidate": "course-guide@1",
                "requestId": str(uuid4()),
                "semantic": True,
            },
        )
        emit(f, submitted=job["id"], dataset=key)
        for _ in range(210):
            r = need("quality/runs/" + job["id"])
            if r["run"]["status"] not in ("QUEUED", "RUNNING"):
                emit(f, run=r["run"], results=r["results"])
                if r["run"]["status"] != "COMPLETE" or r["run"]["stale"]:
                    raise ValueError("Invalid run")
                return
            sleep(4)
        raise TimeoutError(job["id"])


if __name__ == "__main__":
    run("meeting20")
