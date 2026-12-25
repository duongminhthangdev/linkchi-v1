package vn.linkchi.core
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import java.time.*
class MutClock(var t: Instant): Clock(){ override fun instant()=t; override fun getZone()=ZoneId.of("Asia/Ho_Chi_Minh"); override fun withZone(z:ZoneId)=this }
class FakeTx: TransactionRepository { val m=MutableStateFlow(mapOf<String,Transaction>())
  override fun observeByMonth(month:YearMonth)=m.map{x->x.values.filter{it.month==month}}; override fun observeHistory(query:HistoryQuery)=m.map{it.values.toList()}
  override suspend fun recentPayees(limit:Int)=emptyList<Payee>(); override suspend fun lastCategory(payeeId:String)=m.value.values.filter{it.payeeId==payeeId&&it.status!=Status.CANCELLED}.maxByOrNull{it.createdAt}?.categoryId
  override suspend fun countByCategory(categoryId:String)=m.value.values.count{it.categoryId==categoryId}; override suspend fun moveCategory(from:String,to:String){m.value=m.value.mapValues{(_,v)->if(v.categoryId==from)v.recategorize(to) else v}}
  override fun observeByCategory(categoryId:String,month:YearMonth)=m.map{x->x.values.filter{it.categoryId==categoryId&&it.month==month}}
  override suspend fun findById(id:String)=m.value[id]; override suspend fun findPending()=m.value.values.filter{it.status==Status.PENDING}
  override suspend fun save(tx:Transaction){m.value=m.value+(tx.id to tx)}; override suspend fun delete(id:String){m.value=m.value-id} }
class FakePayee: PayeeRepository{ val l=mutableMapOf<BankAccount,Payee>(); override suspend fun findById(id:String)=l.values.find{it.id==id}; override suspend fun findByAccount(a:BankAccount)=l[a]; override suspend fun save(p:Payee){l[p.account]=p} }
class FakeLimit(vararg x:MonthlyLimit):LimitRepository{ val l=MutableStateFlow(x.toList()); override fun observeAll()=l; override fun observeHistory(categoryId:String)=l.map{a->a.filter{it.categoryId==categoryId}}; override suspend fun save(l:MonthlyLimit){this.l.value=this.l.value.filterNot{it.categoryId==l.categoryId&&it.month==l.month}+l} }
class FakeCat(vararg x:Category):CategoryRepository{ val m=MutableStateFlow(x.associateBy{it.id}); override fun observeAll()=m.map{it.values.toList()}; override fun observe(id:String)=m.map{it[id]}; override suspend fun findAll()=m.value.values.toList(); override suspend fun save(c:Category){m.value=m.value+(c.id to c)}; override suspend fun delete(id:String){m.value=m.value-id} }
class FakeOpen(val r:HandOffResult,val ok:Boolean=true):HandOffStrategy{var n=0; override fun supports(app:BankApp)=ok; override suspend fun open(tx:Transaction,payee:Payee,memo:String,app:BankApp):HandOffResult{n++;return r}}
class FakeSch:NotificationScheduler{val s=mutableMapOf<String,Instant>(); override fun schedule(txId:String,remindAt:Instant){s[txId]=remindAt}; override fun cancel(txId:String){s.remove(txId)}}
object Uow:UnitOfWork{ override suspend fun <T> run(block:suspend()->T)=block() }
var pass=0; fun ok(n:String,c:Boolean){ if(c){pass++;println("PASS $n")} else {println("FAIL $n"); kotlin.system.exitProcess(1)} }
fun bad(rule:String,f:()->Unit)=try{f();false}catch(e:RuleViolation){e.message!!.startsWith(rule)}
fun main()=runBlocking{
 val t0=Instant.parse("2026-12-25T03:00:00Z"); val ym=YearMonth.of(2026,12)
 fun tx(id:String,a:Long,s:Status,o:Origin=Origin.TRANSFER)=Transaction(id,null,"an",Money(a),status=s,origin=o,createdAt=t0,month=ym)
 val lim=MonthlyLimit("an",ym,Money(1_000_000))
 fun rig(vararg h:HandOffStrategy)=Triple(FakeTx(),FakeSch(),MutClock(t0)).let{(r,s,c)-> var i=0; Pair(TransferMoney(FakePayee(),r,FakeLimit(lim),FakeCat(Category("an","Ăn uống")),h.toList(),s,Uow,BudgetCalculator(),ConfirmationPolicy(),c){"t${i++}"},Triple(r,s,c))}
 val pos=BudgetCalculator().position(lim,listOf(tx("1",200_000,Status.SUCCESS),tx("2",12_000,Status.PENDING),tx("3",9_000,Status.CANCELLED)))
 ok("R01 còn 788.000",pos.remaining==Money(788_000)); ok("F06 sẽ còn 663.000",pos.remainingAfter(Money(125_000))==Money(663_000))
 ok("R02 vượt chỉ cảnh báo",pos.isOver(Money(800_000)))
 val p=Payee("p",BankAccount("970436","0123456789"),"NGUYEN THI LAN","Cô Lan bán rau",t0)
 val d=TransferDraft(p,NameCheck.Verified("NGUYEN THI LAN"),Money(125_000),"rau","an"); val app=BankApp("VCB","x")
 val(fm,fr)=rig(FakeOpen(HandOffResult.Failed)); ok("R11 mọi cách mở đều lỗi: không còn giao dịch và lịch nhắc",fm.submit(d,app)==SubmitResult.NoAppOpened&&fr.first.m.value.isEmpty()&&fr.second.s.isEmpty())
 val skip=FakeOpen(HandOffResult.Opened,false); val f2=FakeOpen(HandOffResult.Failed); val o3=FakeOpen(HandOffResult.Opened)
 val(m,r)=rig(skip,f2,o3); val res=m.submit(d,app) as SubmitResult.Opened
 ok("A2 thử lần lượt",skip.n==0&&f2.n==1&&o3.n==1); val s=r.first.m.value[res.txId]!!
 ok("Chờ xác nhận, có openedAt, nhắc sau 20 giây",s.status==Status.PENDING&&s.openedAt!=null&&r.second.s[res.txId]==t0.plusSeconds(20))
 ok("Số còn lại trừ ngay",m.observeBudget("an",ym).first().remaining==Money(875_000))
 val c=ConfirmTransfer(r.first,r.second,r.third)
 r.third.t=t0.plusSeconds(1799); ok("R18 chưa tới hạn",c.settleOverdue()==0); r.third.t=t0.plusSeconds(1800); ok("R03 tự chốt",c.settleOverdue()==1&&r.first.m.value[res.txId]!!.settledBy==SettledBy.AUTO)
 c.respond(res.txId,Response.CANCELLED); ok("Phản hồi trễ từ thông báo không đè kết quả",r.first.m.value[res.txId]!!.status==Status.SUCCESS)
 r.first.save(tx("lost",5,Status.PENDING).copy(confirmBy=t0)); ok("R18 không có openedAt thì vẫn chờ",c.settleOverdue()==0)
 c.respond("lost",Response.DISMISSED); ok("R03 vuốt là thành công",r.first.m.value["lost"]!!.status==Status.SUCCESS)
 val z=tx("z",125_000,Status.SUCCESS); val h=z.cancel(t0); ok("R04 hủy rồi khôi phục",h.status==Status.CANCELLED&&h.restore(t0).status==Status.SUCCESS)
 ok("R04 không hủy hai lần",bad("R04"){h.cancel(t0)})
 ok("R05 phần của mình vượt số đã trả thì báo lỗi; bằng 0 thì được",bad("R05"){tx("q",100_000,Status.SUCCESS).adjust(Money(100_001))}&&tx("q",100_000,Status.SUCCESS).adjust(Money.ZERO).countedAmount==Money.ZERO)
 ok("R14 khoản ghi tay xóa được, khoản chuyển thì không",tx("a",1,Status.SUCCESS,Origin.MANUAL).canDelete()&&!z.canDelete())
 ok("R19 sửa số đã trả: đổi theo, giữ nguyên, hoặc hạ xuống",z.correctPaid(Money(150_000)).countedAmount==Money(150_000)&&tx("g",300_000,Status.SUCCESS).adjust(Money(100_000)).correctPaid(Money(320_000)).countedAmount==Money(100_000)&&tx("g",300_000,Status.SUCCESS).adjust(Money(100_000)).correctPaid(Money(80_000)).countedAmount==Money(80_000)&&bad("R19"){z.correctPaid(Money.ZERO)})
 ok("R17 tìm không phân biệt hoa thường và dấu",TextNormalizer.normalize("Cô Lan bán rau").contains(TextNormalizer.normalize("co lan"))&&TextNormalizer.normalize("Đi chợ")=="di cho")
 val an=Category("an","Ăn uống",keywords=setOf("coffee","quán")); val di=Category("di","Đi lại",keywords=setOf("grabxe","taxi12"))
 val k=Categorizer(); ok("R16 gợi ý theo lần trước, rồi từ khóa; không rõ thì trống",k.suggest(di,"HIGHLANDS COFFEE",listOf(an,di))==di&&k.suggest(null,"HIGHLANDS COFFEE",listOf(an,di))==an&&k.suggest(null,"NGUYEN VAN A",listOf(an,di))==null&&k.suggest(null,"coffee grabxe",listOf(an,di))==null)
 ok("R13 ẩn thì không gợi ý",k.suggest(an.copy(isHidden=true),"coffee",listOf(an.copy(isHidden=true)))==null)
 val pr=FakePayee(); var calls=0; var ans:LookupResult=LookupResult.Found("LE VAN B"); val st=StartTransfer(pr,object:PayeeNameLookup{override suspend fun lookup(account:BankAccount):LookupResult{calls++;return ans}},r.first,FakeCat(an,di),k,{"n"})
 pr.save(p); ok("Tên còn mới thì không tra lại",st.checkName(st.fromAccount(p.account),t0.plusSeconds(9)).nameCheck is NameCheck.Verified&&calls==0)
 val mm=st.checkName(st.fromAccount(p.account),t0+Duration.ofDays(91)).copy(amount=Money(1),categoryId="an"); ok("N13 lệch tên thì chặn tới khi xác nhận",mm.nameCheck is NameCheck.Mismatch&&!mm.isReady()&&mm.acceptName().isReady())
 ans=LookupResult.NotFound; ok("Tài khoản không tồn tại thì không cho chuyển",!st.checkName(st.fromAccount(BankAccount("970436","9")),t0).copy(amount=Money(1),categoryId="an").isReady())
 ans=LookupResult.Unavailable; ok("Không tra được vẫn đi tiếp",st.checkName(st.fromAccount(BankAccount("970436","9")),t0).copy(amount=Money(1),categoryId="an").isReady())
 ok("Bốn cách vào ra cùng bản nháp",st.fromQr(QrContent(p.account,Money(7),"x")).copy(amount=null,memo="")==st.fromPayee("p")&&st.fromPayee("p")==st.fromAccount(p.account))
 ok("Đang tra tên thì chưa cho chuyển",!st.fromAccount(p.account).copy(amount=Money(1),categoryId="an").isReady())
 ok("sourceBank và memo được ghi",s.sourceBank=="VCB"&&s.memo=="rau")
 // R07
 val hcm=MutClock(Instant.parse("2026-12-31T16:55:00Z")); val r7=FakeTx(); val m7=TransferMoney(FakePayee(),r7,FakeLimit(),FakeCat(an),listOf(FakeOpen(HandOffResult.Opened)),FakeSch(),Uow,BudgetCalculator(),ConfirmationPolicy(),hcm){"n7"}
 m7.submit(d,app); hcm.t=Instant.parse("2026-12-31T17:10:00Z"); ConfirmTransfer(r7,FakeSch(),hcm).respond("n7",Response.SUCCESS)
 ok("R07 tạo 23:55 31/12, xác nhận 01/01 vẫn thuộc tháng 12",r7.observeByMonth(ym).first().size==1&&r7.observeByMonth(ym.plusMonths(1)).first().isEmpty())
 // R06, R13
 val jan=ym.plusMonths(1); ok("R06 tháng 1 lấy lại hạn mức tháng 12, không cộng dồn",LimitPolicy.effective(an,jan,listOf(lim))?.amount==Money(1_000_000))
 ok("R06 đặt 0 là bỏ",BudgetCalculator().position(LimitPolicy.effective(an,jan,listOf(lim,lim.copy(month=jan,amount=Money.ZERO))),listOf()).remaining==null)
 ok("R13 danh mục ẩn không lấy lại hạn mức",LimitPolicy.effective(an.copy(isHidden=true),jan,listOf(lim))==null)
 // UC2
 val cr=FakeCat(an,di,Category("nb","Nội bộ",isSpending=false)); val tr=FakeTx(); val mc=ManageCategory(cr,tr,FakeLimit(),Uow); val mt=ManageTransaction(tr,MutClock(t0)){"m${tr.m.value.size}"}
 suspend fun badS(rule:String,f:suspend()->Unit)=try{f();false}catch(e:RuleViolation){e.message!!.startsWith(rule)}
 ok("R13 tên trùng",badS("R13"){mc.save(Category("x"," ăn uống "))})
 val a1=mt.addManual(Money(45_000),"an"); mt.addManual(Money(30_000),"di"); mt.addManual(Money(500_000),"nb"); val lr=FakeLimit(lim); val rs=ReviewSpending(tr,cr,lr,InsightEngine(),MutClock(t0))
 ok("R09 chuyển nội bộ không tính",rs.observeReport(ym).first().total==Money(75_000))
 ok("R12 đã có giao dịch thì không xóa",badS("R12"){mc.delete("di")}); ok("R12 không gộp chi tiêu với nội bộ",badS("R12"){mc.merge("nb","an")})
 mc.merge("di","an"); ok("F09 gộp không đổi tổng",rs.observeReport(ym).first().total==Money(75_000)&&cr.findAll().none{it.id=="di"})
 mc.save(Category("rong","Rỗng")); mc.delete("rong"); ok("R12 chưa có giao dịch thì xóa",cr.findAll().none{it.id=="rong"})
 mt.correctPaid(a1.id,Money(70_000)); ok("F12 sửa số đã trả tăng tổng 25.000",rs.observeReport(ym).first().total==Money(100_000)); mt.deleteManual(a1.id); ok("F13 xóa khoản ghi tay",tr.findById(a1.id)==null)
 ok("R15 hiện cả hai tên",p.labels()==listOf("Cô Lan bán rau","NGUYEN THI LAN"))
 // UC5
 val before=rs.observeReport(ym).first().total
 val sr=object:StatementRepository{val l=mutableListOf<StatementImport>(); override suspend fun findByHash(hash:String)=l.find{it.fileHash==hash}; override suspend fun list()=l.toList(); override suspend fun save(s:StatementImport){l+=s}; override suspend fun delete(id:String){l.removeAll{it.id==id}}}
 val tp=object:BankTemplateRepository{val l=mutableListOf<BankTemplate>(); override suspend fun findAll()=l.toList(); override suspend fun save(t:BankTemplate){l+=t}}
 val rd=object:FileReader{override fun supports(file:StatementFile)=file.name.endsWith(".csv"); override fun read(file:StatementFile,password:String?):ReadResult{val s=String(file.content); return if(s.startsWith("LOCK")&&password!="1") ReadResult.NeedsPassword else ReadResult.Rows(s.removePrefix("LOCK").trim().lines().map{it.split(",")})}}
 val im=ImportStatement(sr,listOf(rd),StatementParserFactory(tp),MutClock(t0)){"s${sr.l.size}"}
 val csv=StatementFile("a.csv","h1","Ngay,Tien,Noi dung\n2026-12-25,125000,rau\n2026-12-26,20000,xe\nhong,x,y".toByteArray())
 ok("UC5 ngân hàng lạ",im.preview(csv) is ImportPreview.NeedsTemplate); im.addTemplate(BankTemplate("t","VCB",listOf("Ngay","Tien"),mapOf("date" to 0,"amount" to 1,"description" to 2),true))
 val pv=im.preview(csv) as ImportPreview.Ready; ok("F16 tổng bằng tổng các dòng, dòng lỗi được báo",pv.statement.total()==Money(145_000)&&pv.badRows.size==1); ok("UC5 xem trước không ghi dữ liệu",sr.l.isEmpty())
 im.save(pv); ok("R10 nhập lại tệp thì báo, tổng chi không đổi",im.preview(csv) is ImportPreview.AlreadyImported&&rs.observeReport(ym).first().total==before)
 ok("UC5 mật khẩu và tệp lạ",im.preview(StatementFile("b.csv","h2","LOCK".toByteArray())) is ImportPreview.NeedsPassword&&im.preview(StatementFile("c.pdf","h3",ByteArray(0))) is ImportPreview.Unreadable)
 im.delete(sr.l[0].id); ok("R14 xóa sao kê không ảnh hưởng giao dịch",sr.l.isEmpty()&&rs.observeReport(ym).first().total==before)
 // F09, UC2 bổ sung
 val c0=FakeCat(); val m0=ManageCategory(c0,FakeTx(),lr,Uow); m0.seed(listOf(an,di)); m0.seed(listOf(Category("zz","Khác"))); ok("F09 danh mục mẫu chỉ nạp lần đầu",c0.findAll().size==2)
 m0.hide("an"); val h1=c0.findAll().first{it.id=="an"}.isHidden; m0.unhide("an"); ok("UC2 ẩn rồi bỏ ẩn",h1&&!c0.findAll().first{it.id=="an"}.isHidden)
 m0.setLimit("di",ym,Money(300_000)); ok("F10 đặt hạn mức",lr.l.value.any{it.categoryId=="di"&&it.amount==Money(300_000)})
 // F15
 val ie=InsightEngine(); val today=LocalDate.of(2026,12,25); val cs=listOf(an,di,Category("nb","Nội bộ",isSpending=false))
 val few=ie.evaluate(ym,today,cs,mapOf(),listOf(tx("1",5,Status.SUCCESS))); ok("F15 ít giao dịch thì nói rõ chưa đủ",few.single() is Insight.NotEnoughData)
 val five=listOf(tx("a",200_000,Status.SUCCESS),tx("b",12_000,Status.PENDING),tx("c",125_000,Status.SUCCESS),tx("x",90_000,Status.SUCCESS).recategorize("di"),tx("y",10_000,Status.SUCCESS).recategorize("di"),tx("n",900_000,Status.SUCCESS).recategorize("nb"))
 val i1=ie.evaluate(ym,today,cs,mapOf("an" to Money(1_000_000)),five); val tc=i1.filterIsInstance<Insight.TopCategory>().single(); ok("F15 tiền đi đâu: Ăn uống 77%",tc.categoryId=="an"&&tc.amount==Money(337_000)&&tc.percent==77&&tc.evidence==listOf("a","c","b"))
 val fc=i1.filterIsInstance<Insight.Forecast>().single(); ok("F15 dự báo 417.880, kịp hết tháng",fc.projected==Money(417_880)&&fc.runsOutOn==null)
 val i2=ie.evaluate(ym,today,cs,mapOf("an" to Money(400_000)),five).filterIsInstance<Insight.Forecast>().single(); ok("F15 hạn mức 400.000 thì hết ngày 29",i2.runsOutOn==LocalDate.of(2026,12,29))
 val i3=ie.evaluate(ym,today,cs,mapOf("an" to Money(300_000)),five); ok("F15 vượt 37.000 và có dẫn chứng",i3.filterIsInstance<Insight.OverLimit>().single().let{it.over==Money(37_000)&&it.evidence.first()=="a"}&&i3.none{it is Insight.Forecast})
 ok("F15 tháng cũ không dự báo",ie.evaluate(ym,LocalDate.of(2027,1,20),cs,mapOf("an" to Money(1_000_000)),five).none{it is Insight.Forecast})
 // UC6
 var data="du lieu goc"; val vault=object:DataVault{override suspend fun snapshot()=Snapshot(3,t0,120,8,data.toByteArray()); override suspend fun replace(s:Snapshot){data=String(s.payload)}}
 val bl=BackupLedger(vault,vn.linkchi.infrastructure.AesBackupCodec(),3)
 suspend fun refuse(f:suspend()->Unit)=try{f();false}catch(e:IllegalArgumentException){true}
 ok("UC6 mật khẩu ngắn hoặc không khớp thì từ chối",refuse{bl.export("12345678","12345679")}&&refuse{bl.export("123","123")})
 val file=bl.export("matkhau-dai","matkhau-dai"); ok("UC6 tệp không lộ nội dung",!String(file,Charsets.ISO_8859_1).contains("du lieu"))
 data="da doi"; ok("UC6 sai mật khẩu thì dữ liệu giữ nguyên",bl.open(file,"sai-mat-khau") is BackupPreview.CannotOpen&&data=="da doi")
 ok("UC6 tệp hỏng",bl.open(file.copyOf().also{it[it.size-1]=(it[it.size-1]+1).toByte()},"matkhau-dai") is BackupPreview.CannotOpen&&bl.open(ByteArray(3),"x") is BackupPreview.CannotOpen)
 ok("UC6 tệp từ bản mới hơn",BackupLedger(vault,vn.linkchi.infrastructure.AesBackupCodec(),2).open(file,"matkhau-dai") is BackupPreview.NewerVersion)
 val rd6=bl.open(file,"matkhau-dai") as BackupPreview.Ready; ok("UC6 xem tóm tắt chưa đổi dữ liệu",rd6.snapshot.transactionCount==120&&rd6.snapshot.categoryCount==8&&data=="da doi")
 bl.restore(rd6); ok("UC6 khôi phục đúng dữ liệu gốc",data=="du lieu goc")
 println("TOTAL $pass")
}
