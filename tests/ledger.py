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
        db.execute(sql['REPAIR'],(2,))
        assert db.execute(sql['NEXT'],(2,1003)).fetchone()[0]=='0'
    print("PASS | unknown metadata, durable paging and explicit repair",count)

db=sqlite3.connect(':memory:')
db.execute(sql['CREATE'])
for state in ('audit','probe','missing','ok'):
    db.execute(sql['ADD'],(state,'item.jpg',512,10,99))
    db.execute("UPDATE tasks SET state=? WHERE uri=?",(state,state))
    db.execute(sql['CHANGED'],(513,11,1,state,513,11))
    assert db.execute("SELECT state FROM tasks WHERE uri=?",(state,)).fetchone()[0]==('audit' if state=='ok' else state)
db.execute(sql['ADD'], ('queued','new.jpg',100,11,99))
assert {row[0] for row in db.execute(sql['NEXT_CHECK'],(99,60000))} == {'audit','probe','ok'}
for state in ('audit','probe'):
    db.execute(sql['FAIL'],(state,'unavailable',0,0,state))
    assert state not in [x[0] for x in db.execute(sql['NEXT'],(99,59999))]
    assert (state,state) in [(x[0],x[4]) for x in db.execute(sql['NEXT'],(99,60000))]
    db.execute(sql['FAIL'],(state,'unavailable',60000,60000,state))
    assert db.execute('SELECT attempts,retry FROM tasks WHERE uri=?',(state,)).fetchone()==(2,180000)
db.execute(sql['REPAIR'],(98,))
assert db.execute("SELECT state FROM tasks WHERE uri='missing'").fetchone()[0]=='missing'
db.execute(sql['AUDIT'],(99,))
assert all(x[4]=='audit' for x in db.execute(sql['NEXT_CHECK'],(99,1)))
assert [(x[0],x[4]) for x in db.execute(sql['NEXT'],(99,1)) if x[4]!='audit']==[('queued','pending')]
assert db.execute("SELECT count(*) FROM tasks WHERE state='audit' AND retry=0").fetchone()[0]==4
print("PASS | verify-only queue, metadata changes, bounded retry and repair scope")
