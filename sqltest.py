import sqlite3,time
d=sqlite3.connect(':memory:'); d.execute('PRAGMA foreign_keys=ON'); d.executescript(open('schema.sql').read()); n=0
def ok(m,c):
    global n; assert c,m; n+=1; print('SQL PASS',m)
def bad(q,*a):
    try: d.execute(q,a); return False
    except sqlite3.IntegrityError: return True
d.execute("INSERT INTO category(id,name,color,icon) VALUES('an','Ăn uống','','')"); d.execute("INSERT INTO monthly_limit VALUES('an','2026-12',1000000)")
I="INSERT INTO txn(id,category_id,paid_amount,counted_amount,status,origin,created_at,month) VALUES(?,?,?,?,'SUCCESS','MANUAL',?,'2026-12')"
ok('R08 thiếu danh mục thì bị từ chối',bad(I,'1',None,5,5,0)); ok('R05 phần của mình ngoài khoảng thì bị từ chối',bad(I,'1','an',100000,100001,0) and bad(I,'1','an',5,-1,0)); ok('R19 số đã trả > 0',bad(I,'1','an',0,0,0))
ok('R13 tên duy nhất',bad("INSERT INTO category(id,name,color,icon) VALUES('b','Ăn uống','','')"))
d.execute(I,('1','an',5,5,0)); ok('R12 khóa ngoại chặn xóa',bad("DELETE FROM category WHERE id='an'"))
d.execute("INSERT INTO bank_template VALUES('t','VCB','','',0)"); d.execute("INSERT INTO statement_import VALUES('s','t','h',0)"); ok('R10 trùng mã băm tệp thì bị từ chối',bad("INSERT INTO statement_import VALUES('s2','t','h',0)"))
d.execute("INSERT INTO statement_line(import_id,posted_at,amount,description) VALUES('s','2026-12-25',1,'x')"); d.execute("DELETE FROM statement_import"); ok('R14 xóa sao kê không đụng txn',d.execute('select count(*) from statement_line').fetchone()[0]==0 and d.execute('select count(*) from txn').fetchone()[0]==1)
pl=d.execute("EXPLAIN QUERY PLAN SELECT * FROM txn WHERE category_id='an' AND month='2026-12'").fetchone()[3]; ok('N02 truy vấn theo danh mục và tháng dùng đúng chỉ mục: '+pl,'ix_txn_category' in pl)
print('SQL TOTAL',n)
