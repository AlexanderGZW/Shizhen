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
