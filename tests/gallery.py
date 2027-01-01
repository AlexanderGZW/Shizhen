"""Run the gallery's actual SQLite statements. No Android device or photos required."""
import datetime
import json
import pathlib
import re
import sqlite3
import argparse
import os
import subprocess
import tempfile

source = (pathlib.Path(__file__).resolve().parents[1] / "android/src/GalleryStore.java").read_text("utf8")
sql = {k: json.loads(v) for k, v in re.findall(r'static final String (\w+)=(".*");', source)}
db = sqlite3.connect(":memory:")
db.execute("pragma foreign_keys=on")
db.execute("create table budget(bytes integer)")
db.execute("insert into budget values(0)")
for cmd in ("PHOTOS", "SORT", "TILES", "PLUS", "MINUS", "STAGE"):
    db.execute(sql[cmd])

def publish():
    with db:
        db.execute(sql["PRUNE"], ("a",))
        db.execute(sql["ADD"], ("a",))

count = 50000
dates = [(datetime.date(2014, 1, 1) + datetime.timedelta(days=i)).strftime("%Y%m%d")
         for i in range(3000)]
rows = [(str(i), "1", dates[i % len(dates)]+"120000" if i % 127 else "0"*14, 1, "JPG")
        for i in range(count)]
db.executemany("insert into incoming values(?,?,?,?,?)", rows)
publish()
db.execute("insert into photos(album,ref,version,stamp) values('b','0','1','20290101000000')")
days = list(db.execute(sql["DAYS"], ("a",)))
assert sum(n for _, n in days) == count and days[-1][0] == "00000000"
assert "timeline" in str(list(db.execute("EXPLAIN QUERY PLAN "+sql["FETCH"], ("a", 0))))
seen = []
for offset in range(0, count, 60):
    page = db.execute(sql["FETCH"], ("a", str(offset))).fetchall()
    assert len(page) == min(60, count - offset)
    seen.extend((stamp, key, ref) for key, ref, stamp, _, _ in page)
assert seen == sorted(seen, reverse=True)
assert len({r[2] for r in seen}) == count
for columns in (2, 3, 4):
    first = 0
    for date, n in days:
        for j in range(0, n, columns):
            assert all(row[0][:8] == date for row in seen[first+j:first+min(j+columns,n)])
        first += n
    assert first == count
print("PASS | 50,000 photos, 834 pages, ties, unknown dates, album boundaries and 2/3/4 columns")

def size():
    return db.execute("select bytes from budget").fetchone()[0]

db.executemany("insert or ignore into tiles values(?,?,?)", [(1, 30, b"aa"), (2, 10, b"bbb"), (3, 20, b"c"), (1, 40, b"again")])
def cached(album, extra=""):
    scope = extra + sql["CACHED_ONLY"]
    groups = list(db.execute(sql["DAYS"].replace(" GROUP BY", scope+" GROUP BY"), (album,)))
    page = list(db.execute(sql["FETCH"].replace(" ORDER BY", scope+" ORDER BY"), (album, "0")))
    assert len(page) == sum(n for _, n in groups)
    return [row[0] for row in page]

assert cached("a") == [3, 2, 1] and cached("b") == []
assert cached("a", " AND ref='1'") == [2]
assert size() == 6
db.execute(sql["EVICT"])
assert cached("a") == [3, 1]
assert size() == 3 and not db.execute("select 1 from tiles where id=2").fetchone()
# Journey adds the two user choices to the gallery schema.
db.execute("alter table photos add column f integer not null default 0")
db.execute("alter table photos add column p integer not null default 0")
db.execute("update photos set f=1,p=1 where ref in ('0','2')")
db.execute("update photos set f=1 where ref='1'")
assert db.execute(sql["IMPACT"], ("a",)).fetchone() == (0, 0, 0, 0, 0)
db.execute("update incoming set version='2' where ref='0'")
db.execute("delete from incoming where ref='1'")
db.execute("update incoming set version='' where ref='2'")
assert db.execute(sql["IMPACT"], ("a",)).fetchone() == (3, 2, 3, 2, 2)
db.execute("update incoming set version='1' where ref='2'")
assert db.execute(sql["IMPACT"], ("a",)).fetchone() == (2, 1, 2, 1, 1)
print("PASS | 50,000 photos, refresh impact for missing, changed and unknown versions, favorites, pins and thumbnails")
db.commit()
db.execute(sql["PRUNE"], ("a",))
db.rollback()
assert size() == 3 and db.execute("select count(*) from photos where album='a'").fetchone()[0] == count
publish()
assert size() == 1 and db.execute("select id from photos where album='a' and ref='2'").fetchone()[0] == 3
assert db.execute("select count(*) from photos where album='a'").fetchone()[0] == count-1
db.execute("delete from tiles")
assert not cached("a")
assert size() == 0 and db.execute("select count(*) from photos").fetchone()[0] == count
print("PASS | LRU, cache accounting, rollback, invalidation, incremental refresh, clear without removing index")

# Optional JVM checks execute the actual, unmodified Android sources.
# The month index and local shortlist make no Android framework calls.
parser = argparse.ArgumentParser()
parser.add_argument("--jdk", type=pathlib.Path)
parser.add_argument("--platform", type=pathlib.Path)
args = parser.parse_args()
if args.jdk or args.platform:
    if not args.jdk or not args.platform:
        parser.error("provide both --jdk and --platform (android.jar)")
    project = pathlib.Path(__file__).resolve().parents[1] / "android"
    with tempfile.TemporaryDirectory() as tmp:
        harness = pathlib.Path(tmp) / "GalleryCheck.java"
        harness.write_text("""
package app.shizhen.lan;
import java.util.*;
public class GalleryCheck {
    public static void main(String[] args) {
        List<String> dates=Arrays.asList("00000000","20250702","20250702","20250702","20250702","20250702","20250703","20250704");
        assert Journey.representatives(dates,3).equals(new HashSet<>(Arrays.asList(1,6,7)));
        assert Journey.representatives(dates,8).equals(new HashSet<>(Arrays.asList(1,3,5,6,7)));
        assert Journey.representatives(dates,2).equals(new HashSet<>(Arrays.asList(1,7)));
        assert Journey.representatives(Collections.singletonList("00000000"),1).isEmpty();
        ArrayList<GalleryStore.Day> days=new ArrayList<>();
        int n=0;
        for(String date:new String[]{"20250702","20250701","20240701","00000000"}){
            GalleryStore.Day d=new GalleryStore.Day(date,n,3);
            d.line=n;
            days.add(d);
            n+=3;
        }
        Gallery.Months m=new Gallery.Months(days);
        assert m.starts.equals(Arrays.asList(0,6,9));
        assert m.counts.equals(Arrays.asList(6,3,3));
        assert m.section(0)==0 && m.section(5)==0 && m.section(6)==1 && m.section(11)==2;
        System.out.println("PASS | Android month index, unknown dates, local highlights and daily coverage");
    }
}
""", "utf8")
        cp = os.pathsep.join(map(str, [args.platform, project / "lib/zxing-core-3.5.3.jar", tmp]))
        subprocess.run([args.jdk / "bin/javac", "-encoding", "UTF-8", "-classpath", cp, "-d", tmp,
                        *sorted((project / "src").glob("*.java")), harness], check=True)
        subprocess.run([args.jdk / "bin/java", "-ea", "-classpath", cp,
                        "app.shizhen.lan.GalleryCheck"], check=True)
