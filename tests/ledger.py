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

# Restart after the 384-file JobService limit with an unrelated upload
# sorting before the final verification. The retry must keep the same scope.
import tempfile
with tempfile.TemporaryDirectory() as tmp:
    path=pathlib.Path(tmp)/'restart.sqlite'
    group=55
    with sqlite3.connect(path) as check_db:
        check_db.execute(sql['CREATE'])
        for i in range(385):
            uid=f'checked-{i}'
            check_db.execute(sql['ADD'],(uid,'item.jpg',50,13,group))
            check_db.execute(sql['OK'],('a'*64,50,10,uid))
        check_db.execute(sql['AUDIT'],(group,))
        check_db.execute(sql['ADD'],('new','new.jpg',50,13,group))
        for _ in range(6):
            page=list(check_db.execute(sql['NEXT_CHECK'],(group,1000)))
            assert len(page)==64
            for uri,*_ in page:
                check_db.execute(sql['OK'],('a'*64,50,1000,uri))
    check_db.close()
    with sqlite3.connect(path) as check_db:
        assert check_db.execute(sql['NEXT'],(group,1100)).fetchone()[0]=='new'
        last=list(check_db.execute(sql['NEXT_CHECK'],(group,1100)))
        assert [(x[0],x[4]) for x in last]==[('checked-384','audit')]
        check_db.execute(sql['OK'],('a'*64,50,1100,last[0][0]))
        assert not check_db.execute(sql['NEXT_CHECK'],(group,1200)).fetchall()
        assert [row[0] for row in check_db.execute(sql['NEXT'],(group,1200))]==['new']
    check_db.close()
print("PASS | audit restart with 385 checks and an independent pending upload")

# The first photo fails partway through its second read. Let its sibling
# run immediately and ignore older directory generations and audit retries.
with sqlite3.connect(':memory:') as queue:
    queue.execute(sql['CREATE'])
    for uri, group in [('bad',8), ('good',8), ('stale',7), ('check',8)]:
        queue.execute(sql['ADD'],(uri,'item.jpg',32,1,group))
    queue.execute("UPDATE tasks SET state='sending' WHERE uri='bad'")
    assert queue.execute(sql['NEXT'],(8,0)).fetchone()[0]=='bad'
    for uri, state, now in [('stale','retry',1), ('check','audit',2), ('bad','retry',5000)]:
        queue.execute(sql['FAIL'],(state,'unavailable',now,now,uri))
    assert queue.execute(sql['NEXT_RETRY'],(8,)).fetchone()[0]==65000
    assert [r[0] for r in queue.execute(sql['NEXT'],(8,5000))]==['good']
    queue.execute(sql['OK'],('a'*64,32,5000,'good'))
    assert not any(r[0]=='bad' for r in queue.execute(sql['NEXT'],(8,64999)))
    assert any(r[0]=='bad' for r in queue.execute(sql['NEXT'],(8,65000)))
    queue.execute(sql['OK'],('b'*64,32,65001,'bad'))
    assert queue.execute(sql['NEXT_RETRY'],(8,)).fetchone()[0] is None
print("PASS | a failed source yields to healthy files, retries respect scan scope and deadlines")

# Use the actual Android query with 50k confirmations, including a group of
# ineligible rows that sort first. No source gets selected twice in a day.
with sqlite3.connect(':memory:') as queue:
    queue.execute(sql['CREATE'])
    queue.execute('CREATE INDEX jobs08 ON tasks(seen,updated)')
    digest='ae'*32
    queue.executemany(sql['ADD'],((str(i),'item.jpg',256,10,42) for i in range(50000)))
    queue.execute("UPDATE tasks SET state='ok',updated=1,actual=bytes,digest=?",(digest,))
    excluded=["state='missing'","state='pending'","state='audit'","state='retry'","state='probe'",
              "actual=NULL","actual=1","bytes=-1","stamp=0","digest=NULL","digest='short'",
              "digest=replace(digest,'e','x')","updated=0","updated=999","seen=41"]
    for i,edit in enumerate(excluded):
        queue.execute('UPDATE tasks SET '+edit+' WHERE uri=?',(str(i),))
    selected=queue.execute(sql['SAMPLE'],(42,1,200*1024**2)).fetchall()
    assert [int(row[0]) for row in selected]==list(range(len(excluded),len(excluded)+16))
    for uri,_,expected in selected:
        assert queue.execute(sql['SAMPLED'],(100,'missing','changed',uri,42,'f'*64)).rowcount==0
        assert queue.execute(sql['SAMPLED'],(100,'ok','',uri,42,expected)).rowcount==1
    assert int(queue.execute(sql['SAMPLE'],(42,1,200*1024**2)).fetchone()[0])==len(excluded)+16
    assert queue.execute(sql['SAMPLE'],(42,1,255)).fetchone() is None
    assert queue.execute("SELECT COUNT(*) FROM tasks WHERE state='pending'").fetchone()[0]==1
print("PASS | 50,000 idle backup records, bounded rotation, digest guard and isolated pending uploads")
