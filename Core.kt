package vn.linkchi.core
import kotlinx.coroutines.flow.*
import java.time.*

// ---------- domain: đối tượng giá trị ----------
@JvmInline value class Money(val dong: Long) : Comparable<Money> {
    operator fun plus(o: Money) = Money(dong + o.dong)
    operator fun minus(o: Money) = Money(dong - o.dong)
    override fun compareTo(other: Money) = dong.compareTo(other.dong)
    companion object { val ZERO = Money(0) }
}
data class BankAccount(val bankBin: String, val accountNo: String)

enum class Status { PENDING, SUCCESS, CANCELLED }
enum class Origin { TRANSFER, MANUAL }
enum class SettledBy { USER, AUTO }

class RuleViolation(rule: String, message: String) : Exception("$rule: $message")

// ---------- domain: thực thể ----------
data class Payee(val id: String, val account: BankAccount, val displayName: String?,
                 val nickname: String? = null, val nameCheckedAt: Instant? = null,
                 val isPinned: Boolean = false, val isHidden: Boolean = false) {
    fun labels(): List<String> = listOfNotNull(nickname, displayName).ifEmpty { listOf(account.accountNo) }  // R15
}
data class Category(val id: String, val name: String, val color: String = "", val icon: String = "", val isSpending: Boolean = true,
                    val isHidden: Boolean = false, val keywords: Set<String> = emptySet())
data class MonthlyLimit(val categoryId: String, val month: YearMonth, val amount: Money)

//<<transaction
@ConsistentCopyVisibility                       // copy() cũng chỉ dùng được trong :core
data class Transaction internal constructor(
    val id: String,
    val payeeId: String?,
    val categoryId: String,
    val paidAmount: Money,
    val countedAmount: Money = paidAmount,          // R05
    val status: Status,
    val origin: Origin,
    val createdAt: Instant,
    val month: YearMonth,                          // R07: chốt lúc tạo, không đổi
    val sourceBank: String? = null,
    val memo: String = "",
    val note: String = "",
    val confirmBy: Instant? = null,
    val openedAt: Instant? = null,
    val settledBy: SettledBy? = null,
    val settledAt: Instant? = null,
) {
    init {
        if (paidAmount <= Money.ZERO)
            throw RuleViolation("R19", "Số đã trả phải lớn hơn 0")
        if (countedAmount < Money.ZERO || countedAmount > paidAmount)
            throw RuleViolation("R05", "Số tính vào chi tiêu phải từ 0 đến số đã trả")
    }

    fun markOpened(now: Instant): Transaction {
        expect(Status.PENDING)
        return copy(openedAt = now)
    }

    fun confirm(by: SettledBy, now: Instant): Transaction {
        expect(Status.PENDING)
        if (by == SettledBy.AUTO && !isOverdue(now))
            throw RuleViolation("R18", "Chưa đủ điều kiện tự chốt")
        return copy(status = Status.SUCCESS, settledBy = by, settledAt = now)
    }

    fun cancel(now: Instant): Transaction {         // R04: chỉ người dùng
        expect(Status.PENDING, Status.SUCCESS)
        return copy(status = Status.CANCELLED, settledBy = SettledBy.USER, settledAt = now)
    }

    fun restore(now: Instant): Transaction {
        expect(Status.CANCELLED)
        return copy(status = Status.SUCCESS, settledBy = SettledBy.USER, settledAt = now)
    }

    fun adjust(counted: Money) = copy(countedAmount = counted)      // R05

    fun correctPaid(paid: Money) = copy(   // R19
        paidAmount = paid,
        countedAmount =
            if (countedAmount == paidAmount) paid else minOf(countedAmount, paid),
    )

    fun recategorize(categoryId: String) = copy(categoryId = categoryId)

    fun annotate(note: String) = copy(note = note)

    fun isOverdue(now: Instant) =   // R18
        status == Status.PENDING && openedAt != null &&
            confirmBy != null && now >= confirmBy

    fun canDelete() = origin == Origin.MANUAL   // R14

    private fun expect(vararg allowed: Status) {
        if (status !in allowed) throw RuleViolation("R04", "Không đổi được từ $status")
    }

    companion object {      // chỉ kho dữ liệu dùng, để dựng lại bản đã lưu
        fun load(
            id: String, payeeId: String?, categoryId: String,
            paidAmount: Money, countedAmount: Money, status: Status, origin: Origin,
            createdAt: Instant, month: YearMonth, sourceBank: String?,
            memo: String, note: String, confirmBy: Instant?, openedAt: Instant?,
            settledBy: SettledBy?, settledAt: Instant?,
        ) = Transaction(id, payeeId, categoryId, paidAmount, countedAmount, status, origin,
            createdAt, month, sourceBank, memo, note, confirmBy, openedAt, settledBy, settledAt)
    }
}
//>>transaction

//<<budget
data class BudgetPosition(val limit: Money?, val spent: Money, val pending: Money) {
    val remaining: Money? get() = limit?.let { it - spent - pending }        // R01
    fun remainingAfter(amount: Money): Money? = remaining?.minus(amount)
    fun isOver(amount: Money) = remainingAfter(amount)?.let { it < Money.ZERO } ?: false
}

class BudgetCalculator {
    fun position(limit: MonthlyLimit?, txs: List<Transaction>) = BudgetPosition(
        limit = limit?.amount?.takeIf { it > Money.ZERO },                   // 0 là không đặt hạn mức
        spent = txs.sumOf(Status.SUCCESS),
        pending = txs.sumOf(Status.PENDING),
    )
    private fun List<Transaction>.sumOf(s: Status) =
        filter { it.status == s }.fold(Money.ZERO) { sum, tx -> sum + tx.countedAmount }
}
//>>budget

object LimitPolicy {                                                         // R06, R13
    fun effective(category: Category, month: YearMonth, history: List<MonthlyLimit>): MonthlyLimit? {
        history.find { it.month == month }?.let { return it }
        if (category.isHidden) return null
        return history.filter { it.month < month }.maxByOrNull { it.month }
    }
}

data class Deadlines(val remindAt: Instant, val confirmBy: Instant)
class ConfirmationPolicy(private val remind: Duration = Duration.ofSeconds(20),
                         private val auto: Duration = Duration.ofMinutes(30)) {
    fun deadlines(now: Instant) = Deadlines(now + remind, now + auto)
}

object TextNormalizer {   // R17
    fun normalize(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").replace('đ', 'd').replace('Đ', 'D').lowercase().trim()
}
class Categorizer {   // R16, R13
    fun suggest(last: Category?, text: String, categories: List<Category>): Category? {
        if (last != null && !last.isHidden) return last
        val words = " " + TextNormalizer.normalize(text).split(Regex("[^a-z0-9]+")).joinToString(" ") + " "
        val hits = categories.filter { !it.isHidden }.flatMap { c ->
            c.keywords.map { TextNormalizer.normalize(it) }.filter { " $it " in words }.map { c to it.length } }
        val best = hits.maxOfOrNull { it.second } ?: return null
        return hits.filter { it.second == best }.map { it.first }.distinct().singleOrNull()
    }
}

sealed interface NameCheck {
    data object Checking : NameCheck
    data class Verified(val name: String) : NameCheck
    data object Unavailable : NameCheck
    data class Mismatch(val saved: String, val found: String) : NameCheck
    data object NotFound : NameCheck
}
data class TransferDraft(val payee: Payee, val nameCheck: NameCheck, val amount: Money? = null,
                         val memo: String = "", val categoryId: String? = null) {
    fun isReady() = amount != null && amount > Money.ZERO && categoryId != null &&
        (nameCheck is NameCheck.Verified || nameCheck is NameCheck.Unavailable)
    fun acceptName(): TransferDraft =
        if (nameCheck is NameCheck.Mismatch) copy(nameCheck = NameCheck.Verified(nameCheck.found)) else this
    fun toTransaction(id: String, now: Instant, zone: ZoneId, d: Deadlines, app: BankApp) = Transaction(
        id, payee.id, categoryId!!, amount!!, status = Status.PENDING, origin = Origin.TRANSFER, createdAt = now,
        month = YearMonth.from(now.atZone(zone)), sourceBank = app.code, memo = memo, confirmBy = d.confirmBy)
}

data class QrContent(val account: BankAccount, val amount: Money?, val memo: String)

// ---------- port ----------
data class BankApp(val code: String, val packageName: String)
sealed interface HandOffResult { data object Opened : HandOffResult; data object Failed : HandOffResult }
sealed interface LookupResult { data class Found(val name: String) : LookupResult
    data object NotFound : LookupResult; data object Unavailable : LookupResult }
interface HandOffStrategy { fun supports(app: BankApp): Boolean
    suspend fun open(tx: Transaction, payee: Payee, memo: String, app: BankApp): HandOffResult }
interface InstalledBankApps { fun list(): List<BankApp> }
interface PayeeNameLookup { suspend fun lookup(account: BankAccount): LookupResult }
interface NotificationScheduler { fun schedule(txId: String, remindAt: Instant); fun cancel(txId: String) }
interface UnitOfWork { suspend fun <T> run(block: suspend () -> T): T }
interface PayeeRepository { suspend fun findById(id: String): Payee?; suspend fun findByAccount(a: BankAccount): Payee?; suspend fun save(p: Payee) }
interface LimitRepository { fun observeAll(): Flow<List<MonthlyLimit>>; fun observeHistory(categoryId: String): Flow<List<MonthlyLimit>>; suspend fun save(l: MonthlyLimit) }
interface CategoryRepository { fun observeAll(): Flow<List<Category>>; fun observe(id: String): Flow<Category?>; suspend fun findAll(): List<Category>
    suspend fun save(c: Category); suspend fun delete(id: String) }
data class HistoryQuery(val text: String = "", val month: YearMonth? = null, val categoryId: String? = null)
interface TransactionRepository {
    fun observeByMonth(month: YearMonth): Flow<List<Transaction>>
    fun observeHistory(query: HistoryQuery): Flow<List<Transaction>>
    suspend fun recentPayees(limit: Int): List<Payee>
    suspend fun lastCategory(payeeId: String): String?
    suspend fun countByCategory(categoryId: String): Int
    suspend fun moveCategory(from: String, to: String)
    fun observeByCategory(categoryId: String, month: YearMonth): Flow<List<Transaction>>
    suspend fun findById(id: String): Transaction?
    suspend fun findPending(): List<Transaction>
    suspend fun save(tx: Transaction)
    suspend fun delete(id: String)
}

// ---------- application ----------
class StartTransfer(private val payees: PayeeRepository, private val lookup: PayeeNameLookup,
                    private val transactions: TransactionRepository, private val categories: CategoryRepository,
                    private val categorizer: Categorizer, private val newId: () -> String, private val recheckAfter: Duration = Duration.ofDays(90)) {
    suspend fun fromAccount(a: BankAccount): TransferDraft {
        val p = payees.findByAccount(a) ?: Payee(newId(), a, null)
        return TransferDraft(p, NameCheck.Checking)
    }
    suspend fun fromQr(c: QrContent) = fromAccount(c.account).copy(amount = c.amount, memo = c.memo)
    suspend fun fromPayee(id: String): TransferDraft? = payees.findById(id)?.let { TransferDraft(it, NameCheck.Checking) }
    suspend fun suggestCategory(d: TransferDraft): Category? {
        val all = categories.findAll()
        val last = transactions.lastCategory(d.payee.id)?.let { id -> all.find { it.id == id } }
        return categorizer.suggest(last, listOfNotNull(d.payee.displayName, d.payee.nickname, d.memo).joinToString(" "), all)
    }
    suspend fun recent(limit: Int) = transactions.recentPayees(limit)
    suspend fun rename(id: String, nickname: String?) = edit(id) { it.copy(nickname = nickname) }
    suspend fun pin(id: String, on: Boolean) = edit(id) { it.copy(isPinned = on) }
    suspend fun hide(id: String) = edit(id) { it.copy(isHidden = true) }
    private suspend fun edit(id: String, f: (Payee) -> Payee) { payees.findById(id)?.let { payees.save(f(it)) } }
    suspend fun checkName(d: TransferDraft, now: Instant): TransferDraft {
        val saved = d.payee.displayName; val at = d.payee.nameCheckedAt
        if (saved != null && at != null && now < at + recheckAfter) return d.copy(nameCheck = NameCheck.Verified(saved))
        return when (val r = lookup.lookup(d.payee.account)) {
            is LookupResult.Found -> d.copy(payee = d.payee.copy(displayName = r.name, nameCheckedAt = now),
                nameCheck = if (saved == null || saved == r.name) NameCheck.Verified(r.name) else NameCheck.Mismatch(saved, r.name))
            LookupResult.NotFound -> d.copy(nameCheck = NameCheck.NotFound)
            LookupResult.Unavailable -> d.copy(nameCheck = saved?.let { NameCheck.Verified(it) } ?: NameCheck.Unavailable)
        }
    }
}

sealed interface SubmitResult { data class Opened(val txId: String) : SubmitResult; data object NoAppOpened : SubmitResult }

//<<transfer
class TransferMoney(
    private val payees: PayeeRepository,
    private val transactions: TransactionRepository,
    private val limits: LimitRepository,
    private val categories: CategoryRepository,
    private val strategies: List<HandOffStrategy>,      // đã xếp theo thứ tự ưu tiên
    private val scheduler: NotificationScheduler,
    private val unitOfWork: UnitOfWork,
    private val calculator: BudgetCalculator,
    private val policy: ConfirmationPolicy,
    private val clock: Clock,
    private val newId: () -> String,
) {
    fun observeBudget(categoryId: String, month: YearMonth): Flow<BudgetPosition> =
        combine(
            categories.observe(categoryId),
            limits.observeHistory(categoryId),
            transactions.observeByCategory(categoryId, month),
        ) { category, history, txs ->
            val limit = category?.let { LimitPolicy.effective(it, month, history) }
            calculator.position(limit, txs)
        }

    suspend fun submit(draft: TransferDraft, app: BankApp): SubmitResult {
        check(draft.isReady()) { "Bản nháp chưa đủ thông tin" }
        val now = clock.instant()
        val deadlines = policy.deadlines(now)
        val tx = draft.toTransaction(newId(), now, clock.zone, deadlines, app)

        unitOfWork.run {                        // lưu trước khi mở app
            payees.save(draft.payee)
            transactions.save(tx)
        }
        scheduler.schedule(tx.id, deadlines.remindAt)

        for (strategy in strategies) {
            if (!strategy.supports(app)) continue
            if (strategy.open(tx, draft.payee, draft.memo, app) is HandOffResult.Opened) {
                transactions.save(tx.markOpened(clock.instant()))
                return SubmitResult.Opened(tx.id)
            }
        }
        scheduler.cancel(tx.id)   // R11
        transactions.delete(tx.id)
        return SubmitResult.NoAppOpened
    }
}
//>>transfer

enum class Response { SUCCESS, DISMISSED, CANCELLED }
//<<confirm
class ConfirmTransfer(
    private val transactions: TransactionRepository,
    private val scheduler: NotificationScheduler,
    private val clock: Clock,
) {
    suspend fun respond(id: String, response: Response) {
        val tx = transactions.findById(id) ?: return
        if (tx.status != Status.PENDING) return          // bấm hai lần không gây lỗi
        val now = clock.instant()
        transactions.save(
            if (response == Response.CANCELLED) tx.cancel(now)   // R04
            else tx.confirm(SettledBy.USER, now)   // R03
        )
        scheduler.cancel(id)
    }

    suspend fun settleOverdue(): Int {
        val now = clock.instant()
        val overdue = transactions.findPending().filter { it.isOverdue(now) } // R18
        overdue.forEach {
            transactions.save(it.confirm(SettledBy.AUTO, now))
            scheduler.cancel(it.id)
        }
        return overdue.size
    }
}
//>>confirm

class ManageCategory(private val categories: CategoryRepository, private val transactions: TransactionRepository,
                     private val limits: LimitRepository, private val unitOfWork: UnitOfWork) {
    suspend fun seed(defaults: List<Category>) {                             // F09: danh mục mẫu, chỉ lần chạy đầu
        if (categories.findAll().isEmpty()) unitOfWork.run { defaults.forEach { categories.save(it) } }
    }
    suspend fun save(c: Category) {                                          // thêm và sửa
        if (categories.findAll().any { it.id != c.id && it.name.trim().equals(c.name.trim(), ignoreCase = true) })
            throw RuleViolation("R13", "Tên danh mục đã có")
        categories.save(c)
    }
    suspend fun hide(id: String) = edit(id) { it.copy(isHidden = true) }
    suspend fun unhide(id: String) = edit(id) { it.copy(isHidden = false) }
    suspend fun delete(id: String) {
        if (transactions.countByCategory(id) > 0) throw RuleViolation("R12", "Đã có giao dịch: hãy gộp hoặc ẩn")
        categories.delete(id)
    }
    suspend fun merge(from: String, to: String) {
        val all = categories.findAll().associateBy { it.id }
        if (from == to || all.getValue(from).isSpending != all.getValue(to).isSpending)
            throw RuleViolation("R12", "Chỉ gộp hai danh mục khác nhau, cùng tính hoặc cùng không tính là chi tiêu")
        unitOfWork.run { transactions.moveCategory(from, to); categories.delete(from) }
    }
    suspend fun setLimit(categoryId: String, month: YearMonth, amount: Money) =
        limits.save(MonthlyLimit(categoryId, month, amount))
    private suspend fun edit(id: String, f: (Category) -> Category) {
        categories.findAll().find { it.id == id }?.let { categories.save(f(it)) }
    }
}

class ManageTransaction(private val transactions: TransactionRepository, private val clock: Clock,
                        private val newId: () -> String) {
    fun observeHistory(query: HistoryQuery) = transactions.observeHistory(query)
    suspend fun adjust(id: String, counted: Money) = edit(id) { it.adjust(counted) }
    suspend fun correctPaid(id: String, paid: Money) = edit(id) { it.correctPaid(paid) }
    suspend fun recategorize(id: String, categoryId: String) = edit(id) { it.recategorize(categoryId) }
    suspend fun annotate(id: String, note: String) = edit(id) { it.annotate(note) }
    suspend fun cancel(id: String) = edit(id) { it.cancel(clock.instant()) }
    suspend fun restore(id: String) = edit(id) { it.restore(clock.instant()) }
    suspend fun addManual(amount: Money, categoryId: String, payeeId: String? = null, note: String = ""): Transaction {
        val now = clock.instant()
        return Transaction(newId(), payeeId, categoryId, amount, status = Status.SUCCESS, origin = Origin.MANUAL,
            createdAt = now, month = YearMonth.from(now.atZone(clock.zone)), note = note).also { transactions.save(it) }
    }
    suspend fun deleteManual(id: String) {
        val tx = transactions.findById(id) ?: return
        if (!tx.canDelete()) throw RuleViolation("R14", "Khoản chuyển qua LinkChi chỉ báo hủy")
        transactions.delete(id)
    }
    private suspend fun edit(id: String, f: (Transaction) -> Transaction) {
        transactions.findById(id)?.let { transactions.save(f(it)) }
    }
}

data class SpendingReport(val byCategory: Map<String, Money>, val pending: Money) {
    val total: Money get() = byCategory.values.fold(Money.ZERO, Money::plus)
}
class ReviewSpending(private val transactions: TransactionRepository, private val categories: CategoryRepository,
                     private val limits: LimitRepository, private val engine: InsightEngine, private val clock: Clock) {
    fun observeReport(month: YearMonth): Flow<SpendingReport> =
        combine(transactions.observeByMonth(month), categories.observeAll()) { txs, all ->
            val spending = all.filter { it.isSpending }.map { it.id }.toSet()                               // R09
            val counted = txs.filter { it.categoryId in spending }
            SpendingReport(
                counted.filter { it.status == Status.SUCCESS }.groupBy { it.categoryId }
                    .mapValues { (_, l) -> l.fold(Money.ZERO) { s, t -> s + t.countedAmount } },
                counted.filter { it.status == Status.PENDING }.fold(Money.ZERO) { s, t -> s + t.countedAmount })
        }

    fun observeInsights(month: YearMonth): Flow<List<Insight>> =
        combine(transactions.observeByMonth(month), categories.observeAll(), limits.observeAll()) { txs, all, history ->
            val effective = all.mapNotNull { c ->
                LimitPolicy.effective(c, month, history.filter { it.categoryId == c.id })?.let { c.id to it.amount }
            }.toMap().filterValues { it > Money.ZERO }
            engine.evaluate(month, LocalDate.now(clock), all, effective, txs)
        }
}

// ---------- nhận định (F15) ----------
sealed interface Insight {
    val evidence: List<String>                                   // id các giao dịch dẫn chứng
    data class TopCategory(val categoryId: String, val amount: Money, val percent: Int, override val evidence: List<String>) : Insight
    data class Forecast(val categoryId: String, val projected: Money, val runsOutOn: LocalDate?, override val evidence: List<String>) : Insight
    data class OverLimit(val categoryId: String, val over: Money, override val evidence: List<String>) : Insight
    data class NotEnoughData(val reason: String, override val evidence: List<String> = emptyList()) : Insight
}
//<<insight
class InsightEngine(private val minTransactions: Int = 5, private val minDays: Int = 7) {
    fun evaluate(month: YearMonth, today: LocalDate, categories: List<Category>,
                 limits: Map<String, Money>, txs: List<Transaction>): List<Insight> {
        val spending = categories.filter { it.isSpending }.map { it.id }.toSet()
        val used = txs.filter { it.categoryId in spending && it.status != Status.CANCELLED }
        if (used.size < minTransactions)
            return listOf(Insight.NotEnoughData("Cần ít nhất $minTransactions giao dịch"))
        val groups = used.groupBy { it.categoryId }
        val sums = groups.mapValues { (_, l) ->
            l.fold(Money.ZERO) { s, t -> s + t.countedAmount }
        }
        val total = sums.values.fold(Money.ZERO, Money::plus)
        val result = mutableListOf<Insight>()

        // Câu 1: tiền đi đâu
        val top = sums.maxBy { it.value.dong }
        if (total > Money.ZERO) result += Insight.TopCategory(top.key, top.value,
            Math.round(top.value.dong * 100.0 / total.dong).toInt(),
            largest(groups.getValue(top.key)))

        // Câu 2: có kịp hết tháng, chỉ với tháng hiện tại và đủ số ngày
        val day = today.dayOfMonth
        if (month == YearMonth.from(today) && day >= minDays)
            for ((id, limit) in limits) {
                val sum = sums[id] ?: continue
                if (sum > limit || sum == Money.ZERO) continue
                val projected = Money(sum.dong * month.lengthOfMonth() / day)
                val lastDay = (limit.dong * day / sum.dong).toInt()
                    .coerceIn(day, month.lengthOfMonth())
                val runsOut = if (projected > limit) month.atDay(lastDay) else null
                result += Insight.Forecast(id, projected, runsOut, largest(groups.getValue(id)))
            }

        // Câu 3: vượt vì đâu
        for ((id, limit) in limits) {
            val sum = sums[id] ?: continue
            if (sum > limit)
                result += Insight.OverLimit(id, sum - limit, largest(groups.getValue(id)))
        }
        return result
    }
    private fun largest(l: List<Transaction>) =
        l.sortedByDescending { it.countedAmount }.take(3).map { it.id }
}
//>>insight

// ---------- sao lưu (F17) ----------
class Snapshot(val schemaVersion: Int, val createdAt: Instant, val transactionCount: Int, val categoryCount: Int, val payload: ByteArray)
interface DataVault { suspend fun snapshot(): Snapshot; suspend fun replace(s: Snapshot) }   // replace: thay hết hoặc không đổi gì
interface BackupCodec { fun encode(s: Snapshot, password: String): ByteArray; fun decode(file: ByteArray, password: String): Snapshot? }
sealed interface BackupPreview {
    data object CannotOpen : BackupPreview                      // sai mật khẩu hoặc tệp hỏng
    data object NewerVersion : BackupPreview
    data class Ready(val snapshot: Snapshot) : BackupPreview
}
//<<backup
class BackupLedger(
    private val vault: DataVault,
    private val codec: BackupCodec,
    private val currentVersion: Int,
) {
    suspend fun export(password: String, repeated: String): ByteArray {
        require(password.length >= 8) { "Mật khẩu cần ít nhất 8 ký tự" }
        require(password == repeated) { "Hai lần nhập mật khẩu không khớp" }
        return codec.encode(vault.snapshot(), password)
    }
    fun open(file: ByteArray, password: String): BackupPreview {
        val snapshot = codec.decode(file, password) ?: return BackupPreview.CannotOpen
        return if (snapshot.schemaVersion > currentVersion) BackupPreview.NewerVersion
        else BackupPreview.Ready(snapshot)
    }
    suspend fun restore(ready: BackupPreview.Ready) = vault.replace(ready.snapshot)
}
//>>backup

// ---------- sao kê ----------
data class StatementFile(val name: String, val hash: String, val content: ByteArray)
data class StatementLine(val postedAt: LocalDate, val amount: Money, val description: String, val bankRef: String? = null)
data class StatementImport(val id: String, val templateId: String, val fileHash: String, val importedAt: Instant,
                           val lines: List<StatementLine>) {
    val periodFrom: LocalDate? get() = lines.minOfOrNull { it.postedAt }
    val periodTo: LocalDate? get() = lines.maxOfOrNull { it.postedAt }
    fun total(): Money = lines.fold(Money.ZERO) { s, l -> s + l.amount }
}
data class BankTemplate(val id: String, val bankCode: String, val signature: List<String>, val columns: Map<String, Int>,
                        val isCustom: Boolean = false) {
    fun matches(rows: List<List<String>>) = rows.any { it.containsAll(signature) }
    fun toLine(row: List<String>): StatementLine? = runCatching {
        StatementLine(LocalDate.parse(row[columns.getValue("date")]), Money(row[columns.getValue("amount")].toLong()),
            row[columns.getValue("description")], columns["ref"]?.let { row[it] })
    }.getOrNull()
}
sealed interface ReadResult { data class Rows(val rows: List<List<String>>) : ReadResult
    data object NeedsPassword : ReadResult; data object Unreadable : ReadResult }
interface FileReader { fun supports(file: StatementFile): Boolean; fun read(file: StatementFile, password: String?): ReadResult }
interface BankTemplateRepository { suspend fun findAll(): List<BankTemplate>; suspend fun save(t: BankTemplate) }
interface StatementRepository { suspend fun findByHash(hash: String): StatementImport?; suspend fun list(): List<StatementImport>
    suspend fun save(s: StatementImport); suspend fun delete(id: String) }

class StatementParser(private val template: BankTemplate) {
    fun parse(rows: List<List<String>>): Pair<List<StatementLine>, List<List<String>>> {
        val body = rows.dropWhile { !it.containsAll(template.signature) }.drop(1)
        val parsed = body.map { it to template.toLine(it) }
        return parsed.mapNotNull { it.second } to parsed.filter { it.second == null }.map { it.first }
    }
}
class StatementParserFactory(private val templates: BankTemplateRepository) {
    suspend fun create(rows: List<List<String>>): Pair<BankTemplate, StatementParser>? =
        templates.findAll().find { it.matches(rows) }?.let { it to StatementParser(it) }
    suspend fun register(template: BankTemplate) = templates.save(template)
}
sealed interface ImportPreview {
    data class AlreadyImported(val existing: StatementImport) : ImportPreview
    data object NeedsPassword : ImportPreview
    data object Unreadable : ImportPreview
    data class NeedsTemplate(val rows: List<List<String>>) : ImportPreview
    data class Ready(val statement: StatementImport, val badRows: List<List<String>>) : ImportPreview
}
//<<import
class ImportStatement(
    private val statements: StatementRepository,
    private val readers: List<FileReader>,
    private val factory: StatementParserFactory,
    private val clock: Clock,
    private val newId: () -> String,
) {
    suspend fun preview(file: StatementFile, password: String? = null): ImportPreview {
        statements.findByHash(file.hash)?.let {                                  // R10
            return ImportPreview.AlreadyImported(it)
        }
        val reader = readers.find { it.supports(file) } ?: return ImportPreview.Unreadable
        val rows = when (val r = reader.read(file, password)) {
            is ReadResult.Rows -> r.rows
            ReadResult.NeedsPassword -> return ImportPreview.NeedsPassword
            ReadResult.Unreadable -> return ImportPreview.Unreadable
        }
        val (template, parser) = factory.create(rows) ?: return ImportPreview.NeedsTemplate(rows)
        val (lines, bad) = parser.parse(rows)
        return ImportPreview.Ready(
            StatementImport(newId(), template.id, file.hash, clock.instant(), lines), bad)
    }
    suspend fun addTemplate(template: BankTemplate) = factory.register(template)
    suspend fun save(preview: ImportPreview.Ready) = statements.save(preview.statement)
    suspend fun list() = statements.list()
    suspend fun delete(id: String) = statements.delete(id)
}
//>>import
