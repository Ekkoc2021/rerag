"""Independent simulated dispatch system. Read-only application endpoint backed by a mutable SQLite ledger."""
import sqlite3
import time
import rpc

DATABASE = "/state/status.db"
SCENARIOS = [
    ("SHOP", "S100", "RENEWED"),
    ("FIELD", "F100", "BOOKED"),
    ("FIELD", "F101", "WAITING"),
    ("FIELD", "F102", "BOOKED"),
    ("FIELD", "F103", "CANCELLED"),
    ("FIELD", "F104", "WAITING"),
    ("NETWORK", "N100", "CHECKING"),
    ("NETWORK", "N101", "RESOLVED"),
]


def initialize():
    with sqlite3.connect(DATABASE) as db:
        db.execute("""CREATE TABLE IF NOT EXISTS dispatch (
            scene TEXT, reference TEXT PRIMARY KEY, state TEXT, revision INTEGER)""")
        db.executemany("INSERT OR IGNORE INTO dispatch VALUES (?,?,?,1)", SCENARIOS)


def lookup(data):
    ref, scene = data["reference"], data["scene"]
    if not isinstance(ref, str) or len(ref) != 4 or scene not in ("SHOP","FIELD","NETWORK"):
        raise ValueError()
    if ref == "F104":
        # Simulate a slow dependency only for the dedicated synthetic timeout case.
        time.sleep(2.5)
    with sqlite3.connect("file:" + DATABASE + "?mode=ro", uri=True, timeout=0.25) as db:
        row = db.execute("SELECT state,revision FROM dispatch WHERE scene=? AND reference=?",
                         (scene, ref)).fetchone()
    if row is None:
        return {"available": False}
    return dict(available=True, reference=ref, scene=scene, state=row[0], revision=row[1],
                observedAt=int(time.time()))


if __name__ == "__main__":
    initialize()
    rpc.serve("/run/secrets/lab.dispatch.key", {"/v1/status": lookup})
