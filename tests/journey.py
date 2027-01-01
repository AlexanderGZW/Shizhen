"""Check v1 gallery migration, scene materialization, and durable edit identity."""
import json
from pathlib import Path
import re
import sqlite3
import tempfile

src = Path(__file__).resolve().parents[1] / "android/src"

def constants(name):
    s = (src / (name + ".java")).read_text("utf8")
    return {k: json.loads(v) for k, v in re.findall(r'static final String (\w+)=(".*");', s)}

v1 = constants("GalleryStore")
sql = constants("Journey")
with tempfile.TemporaryDirectory() as tmp:
    path = Path(tmp) / "gallery.sqlite"
    db = sqlite3.connect(path)
    db.execute("pragma foreign_keys=on")
    for key in ["PHOTOS","SORT","TILES"]:
        db.execute(v1[key])
    db.executemany("insert into photos(album,ref,version,stamp) values(?,?,?,?)",
                   (("trip-A",str(i),"v1","20251201120000") for i in range(50000)))
    db.execute("insert into tiles values(1,1,?)", (b"cached",))
    db.execute("insert into photos(album,ref,version,stamp) values('trip-B','0','v1','20251201120000')")
    for name in sql["COLUMNS"].split(","):
        db.execute(f"ALTER TABLE photos ADD COLUMN {name} INTEGER NOT NULL DEFAULT 0")
    db.execute("alter table photos add column cluster text not null default ''")
    db.execute("CREATE INDEX scene92 ON photos(album,scene)")
    db.execute(sql["EDITS"])
    assert db.execute("select image from tiles where id=1").fetchone()[0] == b"cached"
    db.execute("update photos set scene=(id-1)/10+1,slot=id-1,reason=case when id%10=1 then 3 else 0 end where album='trip-A'")
    def layout():
        db.execute(sql["GROUPS"])
        db.execute(sql["COUNT"], ("trip-A",))
        db.execute(sql["APPLY"], ("trip-A",))
        db.execute("drop table groups92")
    layout()
    assert db.execute("select sum(cover), sum(chosen), max(members) from photos").fetchone() == (5000,5000,10)
    db.execute("update photos set p=1 where id=3")
    db.execute("update photos set f=1 where id=2")
    layout()
    assert db.execute("select id from photos where scene=1 and chosen and cover").fetchall() == [(3,)]
    db.execute("update photos set pinBlocked=1 where id%10=3 and album='trip-A'")
    db.execute("update photos set p=1 where pinBlocked=1")
    layout()
    assert db.execute("select count(*) from photos where chosen and cover and id%10=1").fetchone() == (5000,)
    assert db.execute("select count(*) from photos where pinBlocked=1 and p=1").fetchone() == (5000,)
    db.execute("update photos set pinBlocked=0 where id=3")
    layout()
    assert db.execute("select id from photos where scene=1 and chosen and cover").fetchall() == [(3,)]
    print("PASS | 5000 restricted pins retained without displacing valid covers, restored after verification")
    db.execute("update photos set p=0 where id=3")
    layout()
    assert db.execute("select id from photos where scene=1 and chosen and cover").fetchall() == [(1,)]
    assert db.execute("select id from photos where f").fetchall() == [(2,)]
    db.execute(sql["QUEUE"], ("trip-A","1","F",5,1,"group1"))
    db.execute(sql["QUEUE"], ("trip-A","1","F",5,0,"group1"))
    db.execute(sql["QUEUE"], ("trip-A","1","P",7,1,"group1"))
    db.commit()
    db.close()
    db = sqlite3.connect(path)
    db.execute("update photos set slot=317,scene=2,cluster='changed' where id=2")
    rows = db.execute(sql["PENDING"], ("trip-A",)).fetchall()
    assert len(rows) == 2 and rows[0][:7] == ("1","F",5,0,"group1",317,2)
    assert rows[1][4] != rows[1][9]
    db.execute(sql["REMOVE"], ("trip-A","1","F"))
    db.execute("delete from photos where id=2")
    assert db.execute(sql["PENDING"], ("trip-A",)).fetchone()[5] is None
    assert not db.execute(sql["PENDING"], ("trip-B",)).fetchall()
    db.close()
print("PASS | v1 cache, 50k photos/5000 covers, fixed and automatic picks, independent favorites, offline remap and missing source")
