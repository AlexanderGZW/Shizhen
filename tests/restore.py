"""Exercise the Android restore queue across process restarts without an SDK."""
import json
import pathlib
import re
import sqlite3
import tempfile

src = (pathlib.Path(__file__).resolve().parents[1] / "android/src/RestoreFiles.java").read_text("utf8")
sql = {k: json.loads(v) for k, v in re.findall(r'static final String (\w+)=(".*");', src)}
with tempfile.TemporaryDirectory() as folder:
    path = pathlib.Path(folder) / "restore93.sqlite"
    db = sqlite3.connect(path)
    for key in ("JOBS", "WANT"):
        db.execute(sql[key])
    db.execute("INSERT INTO wanted VALUES(?,?,?)", ("opaque", "Travel", 1))
    for i, state in enumerate(("verified", "pending", "failed", "paused", "skipped")):
        db.execute(sql["SAVE"], (str(i) * 64, "camera.nef", 1250000, state, "", i))
    db.commit()
    db.close()

    db = sqlite3.connect(path)
    def pending():
        return {r[0] for r in db.execute(sql["PENDING"])}

    assert pending() == {"1" * 64, "2" * 64, "3" * 64}
    assert db.execute("SELECT ref FROM wanted").fetchone()[0] == "opaque"
    db.execute(sql["SAVE"], ("3" * 64, "renamed.nef", 1250000, "verified", "", 5))
    db.rollback()
    assert "3" * 64 in pending()
    db.execute(sql["SAVE"], ("3" * 64, "renamed.nef", 1250000, "verified", "", 6))
    db.commit()
    assert "3" * 64 not in pending()
    assert db.execute("SELECT count(*) FROM jobs").fetchone()[0] == 5
    db.close()
print("PASS | restore queue restart, identical names, rollback, retry and hash identity")

with sqlite3.connect(":memory:") as db:
    db.execute(sql["WANT"])
    # Upgrade a populated, unindexed request list; ties must be stable.
    db.executemany("INSERT INTO wanted VALUES(?,?,?)",
                   ((str(i), "same label", 1000) for i in range(50000)))
    db.execute(sql["WANTED_INDEX"])
    newest = db.execute(sql["WANTED_PAGE"], (20, 0)).fetchall()
    oldest = db.execute(sql["WANTED_PAGE"], (20, 49980)).fetchall()
    assert newest[0][1] == "49999" and oldest[-1][1] == "0"
    assert len(newest) == len(oldest) == 20
    assert not any("TEMP B-TREE" in row[-1] for row in
                   db.execute("EXPLAIN QUERY PLAN " + sql["WANTED_PAGE"], (20, 49980)))
    remove = "DELETE FROM wanted WHERE " + sql["WITHDRAW"]
    row, ref, label, updated = oldest[-1]
    db.execute("INSERT OR REPLACE INTO wanted VALUES(?,?,?)", (ref, label, updated))
    assert db.execute(remove, (ref, row, updated)).rowcount == 0
    row, ref, _, updated = newest[0]
    assert db.execute(remove, (ref, row, updated)).rowcount == 1
    assert db.execute("SELECT count(*) FROM wanted").fetchone()[0] == 49999
print("PASS | 50,000 restore requests, deterministic pages, one withdrawal and stale confirmation")
