"""Exercise the exact SQL used by the Android queue without an emulator."""
import pathlib, re, sqlite3, json
src=(pathlib.Path(__file__).resolve().parents[1]/"android/src/Ledger.java").read_text("utf8")
sql={k:json.loads(v) for k,v in re.findall(r'static final String (\w+)=(".*");',src)}
for count in [0,1,10001,50000]:
    db=sqlite3.connect(':memory:')
    db.execute(sql['CREATE'])
    db.execute("CREATE INDEX jobs08 ON tasks(seen,updated)")
    for i in range(count):
        db.execute(sql['ADD'],(str(i),'a.jpg',-1,0,1))
    seen=set()
    while True:
        rows=list(db.execute(sql['NEXT'],(1,1000)))
        if not rows:break
        for uri,*_ in rows:
            assert uri not in seen
            seen.add(uri)
            db.execute(sql['OK'],('a'*64,120,1000,uri))
    assert len(seen)==count
    for i in range(count):
        db.execute(sql['REFRESH'],(2,'a.jpg',str(i)))
    assert db.execute(sql['NEXT'],(2,1001)).fetchone() is None
    if count:
        db.execute("update tasks set state='missing' where uri='0'")
        assert not db.execute(sql['NEXT'],(2,1002)).fetchone()
        db.execute(sql['REPAIR'])
        assert db.execute(sql['NEXT'],(2,1003)).fetchone()[0]=='0'
    print("PASS | unknown metadata, durable paging and explicit repair",count)
