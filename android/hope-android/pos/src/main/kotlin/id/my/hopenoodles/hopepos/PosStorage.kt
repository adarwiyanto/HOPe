package id.my.hopenoodles.hopepos

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Currency
import java.util.Locale
import java.util.UUID

internal val wib = ZoneId.of("Asia/Jakarta")
internal const val MAX_MINOR = 999_999_999_999_999L
internal fun rupiah(minor: Long): String = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("id-ID")).apply {
    currency = Currency.getInstance("IDR")
    minimumFractionDigits = if (minor % 100L == 0L) 0 else 2
    maximumFractionDigits = 2
}.format(BigDecimal.valueOf(minor, 2))

@Entity
internal data class CatalogProduct(
    @PrimaryKey val id: Long,
    val name: String,
    val code: String,
    val category: String,
    val imageUrl: String,
    val unitMinor: Long,
    val offlineEligible: Boolean,
    @ColumnInfo(defaultValue = "''") val imageVersion: String = "",
    @ColumnInfo(defaultValue = "''") val cachedImage: String = "",
    @ColumnInfo(defaultValue = "''") val policyVersion: String = "",
    @ColumnInfo(defaultValue = "'{}'") val attributes: String = "{}",
) {
    fun attributesJson() = JSONObject(attributes)
}

@Entity
internal data class CheckoutScope(
    @PrimaryKey val key: Int = 0,
    val cashierId: Long,
    val cashierName: String,
    val branchId: Long,
    val branchName: String,
    val validUntilMillis: Long,
    val demo: Boolean = false,
    @ColumnInfo(defaultValue = "0") val canEditSales: Boolean = false,
)

@Entity
internal data class DraftLine(
    @PrimaryKey val productId: Long,
    val name: String,
    val imageUrl: String,
    val unitMinor: Long,
    val quantity: Int,
    @ColumnInfo(defaultValue = "''") val policyVersion: String = "",
    @ColumnInfo(defaultValue = "''") val bomVersion: String = "",
) {
    val lineTotal: Long get() = Math.multiplyExact(unitMinor, quantity.toLong())
}

@Entity
internal data class PendingDraft(@PrimaryKey val key: Int = 0, val id: String)

@Entity
internal data class SyncSection(@PrimaryKey val name: String, val json: String)

internal fun CheckoutScope.opnameKey() = "opname:$branchId:$cashierId"

@Entity
internal data class DraftOrder(
    @PrimaryKey val key: Int = 0, val orderId: Long, val label: String, val version: String, val points: Int,
)

@Entity
internal data class DraftReward(@PrimaryKey val rewardId: Long, val productId: Long, val name: String,
                                val cost: Int, val quantity: Int)

@Entity
internal data class LocalSale(
    @PrimaryKey val id: String,
    val receiptCode: String,
    val branchId: Long,
    val cashierId: Long,
    val cashierName: String,
    val occurredAt: Long,
    val businessDate: String,
    val total: Long,
    val tender: Long,
    val demo: Boolean = false,
    @ColumnInfo(defaultValue = "'cash'") val paymentMethod: String = "cash",
    @ColumnInfo(defaultValue = "''") val branchName: String = "",
    val proofFile: String? = null,
    val currentCode: String? = null,
    val returnedAt: String? = null,
)

@Entity(
    primaryKeys = ["saleId", "productId"],
    foreignKeys = [ForeignKey(entity = LocalSale::class, parentColumns = ["id"], childColumns = ["saleId"])],
)
internal data class LocalSaleLine(
    val saleId: String, val productId: Long, val name: String, val unitMinor: Long, val quantity: Int,
)

@Entity(
    primaryKeys = ["saleId", "rewardId"],
    foreignKeys = [ForeignKey(entity = LocalSale::class, parentColumns = ["id"], childColumns = ["saleId"])],
)
internal data class LocalSaleReward(
    val saleId: String, val rewardId: Long, val productId: Long, val name: String, val cost: Int, val quantity: Int,
)

@Entity(foreignKeys = [ForeignKey(entity = LocalSale::class, parentColumns = ["id"], childColumns = ["saleId"])])
internal data class SaleOutbox(
    @PrimaryKey val saleId: String,
    val body: String,
    val state: String = "PENDING",
    val serverCode: String? = null,
)

@Entity
internal data class SaleChange(
    @PrimaryKey val id: String, val saleId: String, val branchId: Long, val userId: Long,
    val action: String, val body: String, val state: String = "PENDING", val result: String? = null,
)

@Entity(foreignKeys = [ForeignKey(entity = LocalSale::class, parentColumns = ["id"], childColumns = ["saleId"])])
internal data class SalePrint(@PrimaryKey val saleId: String, val state: String = "QUEUED")

internal data class DailyTotals(val sales: Int, val totalMinor: Long)

@Dao
internal interface PosDao {
    @Query("SELECT * FROM CatalogProduct ORDER BY name") fun catalog(): Flow<List<CatalogProduct>>
    @Query("SELECT * FROM CatalogProduct WHERE imageVersion <> '' AND cachedImage = ''") suspend fun missingImages(): List<CatalogProduct>
    @Query("UPDATE CatalogProduct SET cachedImage=:path WHERE id=:id AND imageVersion=:version") suspend fun setImage(id: Long, version: String, path: String)
    @Query("SELECT * FROM CheckoutScope LIMIT 1") fun scopeFlow(): Flow<CheckoutScope?>
    @Query("SELECT * FROM DraftLine ORDER BY rowid") fun draftFlow(): Flow<List<DraftLine>>
    @Query("SELECT * FROM DraftOrder LIMIT 1") fun orderFlow(): Flow<DraftOrder?>
    @Query("SELECT * FROM DraftReward ORDER BY rewardId") fun rewardsFlow(): Flow<List<DraftReward>>
    @Query("SELECT * FROM SyncSection WHERE name=:name") fun sectionFlow(name: String): Flow<SyncSection?>
    @Query("SELECT * FROM SyncSection WHERE name=:name") suspend fun section(name: String): SyncSection?
    @Query("SELECT * FROM LocalSale ORDER BY occurredAt DESC LIMIT 300") fun history(): Flow<List<LocalSale>>
    @Query("SELECT COUNT(*) AS sales, COALESCE(SUM(total), 0) AS totalMinor FROM LocalSale WHERE businessDate=:day AND branchId=:branch AND demo=0 AND returnedAt IS NULL")
    fun dailyTotals(day: String, branch: Long): Flow<DailyTotals>
    @Query("SELECT * FROM SaleOutbox ORDER BY rowid") fun outboxFlow(): Flow<List<SaleOutbox>>
    @Query("SELECT * FROM SaleChange ORDER BY rowid") fun changesFlow(): Flow<List<SaleChange>>
    @Query("SELECT * FROM SalePrint") fun printFlow(): Flow<List<SalePrint>>
    @Query("SELECT * FROM CheckoutScope LIMIT 1") suspend fun scope(): CheckoutScope?
    @Query("DELETE FROM CheckoutScope") suspend fun clearScope()
    @Query("""SELECT EXISTS(SELECT 1 FROM SaleOutbox o JOIN LocalSale s ON s.id=o.saleId
        WHERE s.cashierId=:user AND s.branchId=:branch AND o.state!='ACKED')
        OR EXISTS(SELECT 1 FROM SaleChange WHERE userId=:user AND branchId=:branch AND state!='ACKED')""")
    suspend fun hasUnconfirmedSales(user: Long, branch: Long): Boolean
    @Query("SELECT * FROM CatalogProduct WHERE id=:id") suspend fun product(id: Long): CatalogProduct?
    @Query("SELECT * FROM DraftLine WHERE productId=:id") suspend fun draftLine(id: Long): DraftLine?
    @Query("SELECT * FROM PendingDraft LIMIT 1") suspend fun draftId(): PendingDraft?
    @Query("SELECT * FROM DraftOrder LIMIT 1") suspend fun draftOrder(): DraftOrder?
    @Query("SELECT * FROM DraftReward ORDER BY rewardId") suspend fun draftRewards(): List<DraftReward>
    @Query("SELECT * FROM DraftLine ORDER BY rowid") suspend fun draft(): List<DraftLine>
    @Query("SELECT COUNT(*) FROM DraftLine") suspend fun draftSize(): Int
    @Query("SELECT * FROM LocalSale WHERE id=:id") suspend fun sale(id: String): LocalSale?
    @Query("SELECT * FROM LocalSaleLine WHERE saleId=:id ORDER BY rowid") suspend fun saleLines(id: String): List<LocalSaleLine>
    @Query("SELECT * FROM LocalSaleReward WHERE saleId=:id ORDER BY rewardId") suspend fun saleRewards(id: String): List<LocalSaleReward>
    @Query("SELECT * FROM SaleOutbox WHERE saleId=:id") suspend fun outbox(id: String): SaleOutbox?
    @Query("""SELECT o.* FROM SaleOutbox o JOIN LocalSale s ON s.id=o.saleId
        WHERE o.state IN ('PENDING','AUTH_REQUIRED') AND s.cashierId=:user AND s.branchId=:branch ORDER BY o.rowid LIMIT 50""")
    suspend fun pending(user: Long, branch: Long): List<SaleOutbox>
    @Query("""SELECT * FROM SaleChange WHERE state IN ('PENDING','AUTH_REQUIRED') AND userId=:user
        AND branchId=:branch ORDER BY rowid LIMIT 50""")
    suspend fun pendingChanges(user: Long, branch: Long): List<SaleChange>
    @Query("""SELECT s.receiptCode FROM LocalSale s JOIN SaleOutbox o ON o.saleId=s.id
        WHERE s.branchId=:branch AND s.demo=0 AND o.state='ACKED' ORDER BY s.receiptCode""")
    suspend fun acknowledgedReceipts(branch: Long): List<String>
    @Query("""SELECT s.id FROM LocalSale s JOIN SaleOutbox o ON o.saleId=s.id
        WHERE s.branchId=:branch AND s.demo=0 AND s.receiptCode=:code AND o.state='ACKED'""")
    suspend fun acknowledgedSaleId(branch: Long, code: String): String?
    @Query("""UPDATE SaleOutbox SET state='PENDING' WHERE state='CONFLICT'
        AND serverCode IN ('QRIS_PROOF_REQUIRED','QRIS_PROOF_INVALID','QRIS_PROOF_MISSING_LOCAL')
        AND saleId IN (SELECT id FROM LocalSale WHERE branchId=:branch AND cashierId=:user AND paymentMethod='qris')""")
    suspend fun retryQrisProofConflicts(user: Long, branch: Long)
    @Query("DELETE FROM SaleChange WHERE saleId=:id") suspend fun deleteSaleChanges(id: String)
    @Query("DELETE FROM LocalSaleLine WHERE saleId=:id") suspend fun deleteSaleLines(id: String)
    @Query("DELETE FROM LocalSaleReward WHERE saleId=:id") suspend fun deleteSaleRewards(id: String)
    @Query("DELETE FROM SalePrint WHERE saleId=:id") suspend fun deleteSalePrint(id: String)
    @Query("DELETE FROM SaleOutbox WHERE saleId=:id") suspend fun deleteSaleOutbox(id: String)
    @Query("DELETE FROM LocalSale WHERE id=:id") suspend fun deleteSale(id: String)
    @Query("SELECT COUNT(*) FROM SaleChange WHERE saleId=:id AND state IN ('PENDING','AUTH_REQUIRED')")
    suspend fun activeChanges(id: String): Int
    @Query("DELETE FROM CatalogProduct") suspend fun clearCatalog()
    @Query("DELETE FROM CatalogProduct WHERE id IN (:ids)") suspend fun removeProducts(ids: List<Long>)
    @Query("DELETE FROM SyncSection WHERE name IN ('categories','bom','stock','opname_products','loyalty','orders','policy','cursor','last_sync')")
    suspend fun clearSections()
    @Query("SELECT json FROM SyncSection WHERE name LIKE :prefix ORDER BY name LIMIT 50")
    suspend fun reportDates(prefix: String): List<String>
    @Query("DELETE FROM SyncSection WHERE name=:name") suspend fun deleteSection(name: String)
    @Query("DELETE FROM DraftLine WHERE productId=:id") suspend fun deleteLine(id: Long)
    @Query("DELETE FROM DraftLine") suspend fun clearLines()
    @Query("DELETE FROM PendingDraft") suspend fun clearDraftId()
    @Query("DELETE FROM DraftOrder") suspend fun clearOrder()
    @Query("DELETE FROM DraftReward") suspend fun clearRewards()
    @Query("DELETE FROM DraftReward WHERE rewardId=:id") suspend fun deleteReward(id: Long)
    @Upsert suspend fun saveCatalog(products: List<CatalogProduct>)
    @Upsert suspend fun saveSection(section: SyncSection)
    @Upsert suspend fun saveScope(scope: CheckoutScope)
    @Upsert suspend fun saveDraft(draft: PendingDraft)
    @Upsert suspend fun saveOrder(order: DraftOrder)
    @Upsert suspend fun saveReward(reward: DraftReward)
    @Upsert suspend fun saveLine(line: DraftLine)
    @Insert suspend fun addSale(sale: LocalSale)
    @Insert suspend fun addSaleLines(lines: List<LocalSaleLine>)
    @Insert suspend fun addSaleRewards(rewards: List<LocalSaleReward>)
    @Insert suspend fun enqueue(outbox: SaleOutbox)
    @Insert suspend fun enqueueChange(change: SaleChange)
    @Insert suspend fun queuePrint(job: SalePrint)
    @Query("UPDATE SaleOutbox SET state=:state, serverCode=:code WHERE saleId=:saleId AND state IN ('PENDING','AUTH_REQUIRED')")
    suspend fun recordSync(saleId: String, state: String, code: String?)
    @Query("UPDATE SaleChange SET state=:state, result=:result WHERE id=:id AND state IN ('PENDING','AUTH_REQUIRED')")
    suspend fun recordChange(id: String, state: String, result: String?)
    @Query("UPDATE LocalSale SET currentCode=:code, returnedAt=:returnedAt WHERE receiptCode=:base AND branchId=:branch")
    suspend fun updateWebsiteVersion(base: String, branch: Long, code: String, returnedAt: String?)
    @Query("UPDATE SaleOutbox SET state='AUTH_REQUIRED' WHERE state='PENDING' AND saleId IN (SELECT id FROM LocalSale WHERE cashierId=:user AND branchId=:branch)")
    suspend fun suspendSync(user: Long, branch: Long)
    @Query("UPDATE SaleChange SET state='AUTH_REQUIRED' WHERE state='PENDING' AND userId=:user AND branchId=:branch")
    suspend fun suspendChanges(user: Long, branch: Long)
    @Query("UPDATE CheckoutScope SET validUntilMillis=0 WHERE validUntilMillis=:until")
    suspend fun revokeScope(until: Long)
    @Query("UPDATE SalePrint SET state=:state WHERE saleId=:saleId AND state=:expected")
    suspend fun updatePrint(saleId: String, expected: String, state: String): Int
    @Query("UPDATE SalePrint SET state='UNCERTAIN' WHERE state='SENDING'")
    suspend fun recoverPrint()
}

internal val posMigration1To2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE CatalogProduct ADD COLUMN imageVersion TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE CatalogProduct ADD COLUMN cachedImage TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE CatalogProduct ADD COLUMN policyVersion TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE CatalogProduct ADD COLUMN attributes TEXT NOT NULL DEFAULT '{}'")
        db.execSQL("ALTER TABLE CheckoutScope ADD COLUMN canEditSales INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE DraftLine ADD COLUMN policyVersion TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE DraftLine ADD COLUMN bomVersion TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE LocalSale ADD COLUMN paymentMethod TEXT NOT NULL DEFAULT 'cash'")
        db.execSQL("ALTER TABLE LocalSale ADD COLUMN branchName TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE LocalSale ADD COLUMN proofFile TEXT")
        db.execSQL("ALTER TABLE LocalSale ADD COLUMN currentCode TEXT")
        db.execSQL("ALTER TABLE LocalSale ADD COLUMN returnedAt TEXT")
        db.execSQL("CREATE TABLE SyncSection (name TEXT NOT NULL PRIMARY KEY, json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE DraftOrder (`key` INTEGER NOT NULL PRIMARY KEY, orderId INTEGER NOT NULL, label TEXT NOT NULL, version TEXT NOT NULL, points INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE DraftReward (rewardId INTEGER NOT NULL PRIMARY KEY, productId INTEGER NOT NULL, name TEXT NOT NULL, cost INTEGER NOT NULL, quantity INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE LocalSaleReward (saleId TEXT NOT NULL, rewardId INTEGER NOT NULL, productId INTEGER NOT NULL, name TEXT NOT NULL, cost INTEGER NOT NULL, quantity INTEGER NOT NULL, PRIMARY KEY(saleId,rewardId), FOREIGN KEY(saleId) REFERENCES LocalSale(id))")
        db.execSQL("CREATE TABLE SaleChange (id TEXT NOT NULL PRIMARY KEY, saleId TEXT NOT NULL, branchId INTEGER NOT NULL, userId INTEGER NOT NULL, action TEXT NOT NULL, body TEXT NOT NULL, state TEXT NOT NULL, result TEXT)")
        db.execSQL("DELETE FROM DraftLine WHERE EXISTS (SELECT 1 FROM CheckoutScope WHERE demo=1)")
        db.execSQL("DELETE FROM PendingDraft WHERE EXISTS (SELECT 1 FROM CheckoutScope WHERE demo=1)")
        db.execSQL("DELETE FROM CheckoutScope WHERE demo=1")
        db.execSQL("UPDATE CheckoutScope SET validUntilMillis=0")
        db.execSQL("DELETE FROM CatalogProduct")
    }
}

@Database(
    entities = [CatalogProduct::class, CheckoutScope::class, PendingDraft::class, DraftLine::class,
        LocalSale::class, LocalSaleLine::class, SaleOutbox::class, SalePrint::class, SyncSection::class,
        DraftOrder::class, DraftReward::class, LocalSaleReward::class, SaleChange::class],
    version = 2, exportSchema = true,
)
internal abstract class PosDatabase : RoomDatabase() {
    abstract fun dao(): PosDao

    companion object {
        @Volatile private var instance: PosDatabase? = null
        fun open(context: Context): PosDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, PosDatabase::class.java, "hope-pos-native.db")
                .addMigrations(posMigration1To2).build().also { instance = it }
        }
    }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

internal class PosRepository(private val db: PosDatabase) {
    val dao = db.dao()

    suspend fun requireEmptyCart() {
        check(dao.draftSize() == 0 && dao.draftOrder() == null && dao.draftRewards().isEmpty()) {
            "Selesaikan atau kosongkan keranjang sebelum keluar."
        }
    }

    suspend fun signOut() = db.withTransaction {
        requireEmptyCart()
        clearDraft()
        dao.clearScope()
    }

    suspend fun queueOpname(scope: CheckoutScope, payload: JSONObject) = db.withTransaction {
        check(dao.scope() == scope) { "Sesi kasir sudah berubah." }
        val key = scope.opnameKey()
        val previous = dao.section(key)?.let { JSONObject(it.json) }
        check(previous?.optString("status") != "PENDING") { "Sinkronkan laporan sebelumnya terlebih dahulu." }
        val record = JSONObject().put("status", "PENDING").put("payload", payload.toString())
        dao.saveSection(SyncSection(key, record.toString()))
    }

    suspend fun requireRenewal(scope: CheckoutScope) = db.withTransaction {
        if (scope == dao.scope()) {
            dao.revokeScope(scope.validUntilMillis)
            dao.suspendSync(scope.cashierId, scope.branchId)
            dao.suspendChanges(scope.cashierId, scope.branchId)
        }
    }

    suspend fun applySync(data: JSONObject, scope: CheckoutScope, signIn: Boolean = false) = db.withTransaction {
        val saved = dao.scope()
        if (signIn) {
            check(saved == null || (saved.branchId == scope.branchId && saved.cashierId == scope.cashierId)
                || dao.draftId() == null) { "Kosongkan keranjang kasir sebelumnya sebelum pindah akun." }
        } else if (saved != scope) {
            return@withTransaction
        }
        if (data.getBoolean("full")) {
            dao.clearCatalog()
            dao.clearSections()
        }
        data.getJSONArray("removed_product_ids").let { ids ->
            (0 until ids.length()).map { ids.getLong(it) }.chunked(500).forEach { dao.removeProducts(it) }
        }
        val products = data.getJSONArray("products").objects().map { row ->
            val id = row.getLong("id")
            val version = row.getString("image_version")
            val prior = if (data.getBoolean("full")) null else dao.product(id)
            CatalogProduct(id, row.getString("name"), id.toString(), row.getString("category"),
                row.getString("image_url"), row.getLong("unit_minor"), true, version,
                prior?.takeIf { it.imageVersion == version }?.cachedImage.orEmpty(),
                row.getString("policy_version"), row.toString())
        }
        dao.saveCatalog(products)
        for (name in listOf("categories", "bom", "stock", "opname_products", "loyalty", "orders", "policy")) {
            if (data.has(name)) dao.saveSection(SyncSection(name, data.get(name).toString()))
        }
        data.optJSONArray("report_days")?.let { days ->
            for (i in 0 until days.length()) {
                val day = days.getString(i)
                dao.saveSection(SyncSection("needs_report:${scope.branchId}:$day", day))
            }
        }
        dao.saveSection(SyncSection("cursor", data.getLong("cursor").toString()))
        dao.saveSection(SyncSection("last_sync", System.currentTimeMillis().toString()))
        if (signIn) dao.saveScope(scope)
    }

    private suspend fun rows(section: String): List<JSONObject> =
        dao.section(section)?.let { JSONArray(it.json).objects() }.orEmpty()

    private suspend fun liveScope(): CheckoutScope {
        val scope = requireNotNull(dao.scope()) { "Kasir belum terhubung." }
        check(!scope.demo && scope.validUntilMillis > System.currentTimeMillis() && dao.section("cursor") != null) {
            "Otorisasi offline berakhir. Masuk ulang ke HOPe."
        }
        return scope
    }

    private suspend fun newLine(product: CatalogProduct, quantity: Int): DraftLine {
        val bom = rows("bom").firstOrNull { it.getLong("finished_product_id") == product.id }?.getString("version").orEmpty()
        return DraftLine(product.id, product.name, product.cachedImage, product.unitMinor, quantity, product.policyVersion, bom)
    }

    suspend fun changeQuantity(id: Long, delta: Int): Unit = db.withTransaction {
        val existing = dao.draftLine(id)
        val quantity = (existing?.quantity ?: 0) + delta
        if (quantity <= 0) {
            dao.deleteLine(id)
            return@withTransaction
        }
        require(quantity <= 999) { "Maksimum 999 unit per produk." }
        liveScope()
        val product = requireNotNull(dao.product(id)) { "Produk sudah tidak tersedia. Hapus dari keranjang." }
        if (existing == null) require(dao.draftSize() < 150) { "Maksimum 150 produk berbeda per transaksi." }
        if (dao.draftId() == null) dao.saveDraft(PendingDraft(id = UUID.randomUUID().toString()))
        dao.saveLine(existing?.copy(quantity = quantity) ?: newLine(product, quantity))
    }

    suspend fun loadOrder(id: Long) = db.withTransaction {
        liveScope()
        check(dao.draftSize() == 0 && dao.draftOrder() == null) { "Kosongkan keranjang terlebih dahulu." }
        val order = requireNotNull(rows("orders").firstOrNull { it.getLong("id") == id }) { "Pesanan sudah tidak tersedia." }
        val quantities = order.getJSONArray("items").objects().groupingBy { it.getLong("product_id") }
            .fold(0) { sum, row -> sum + row.getInt("qty") }
        require(quantities.isNotEmpty() && quantities.size <= 150) { "Item pesanan tidak dapat dimuat." }
        for ((pid, qty) in quantities) {
            require(qty in 1..999) { "Jumlah item pesanan di luar batas." }
            val product = requireNotNull(dao.product(pid)) { "Produk pesanan sudah tidak tersedia di POS." }
            dao.saveLine(newLine(product, qty))
        }
        dao.saveDraft(PendingDraft(id = UUID.randomUUID().toString()))
        dao.saveOrder(DraftOrder(orderId = id, label = order.getString("order_code"),
            version = order.getString("version"), points = order.getInt("loyalty_points")))
    }

    suspend fun changeReward(id: Long, delta: Int): Unit = db.withTransaction {
        liveScope()
        val order = requireNotNull(dao.draftOrder()) { "Reward memerlukan pesanan aktif." }
        val chosen = dao.draftRewards()
        val existing = chosen.find { it.rewardId == id }
        val quantity = (existing?.quantity ?: 0) + delta
        if (quantity <= 0) {
            dao.deleteReward(id)
            return@withTransaction
        }
        val reward = requireNotNull(rows("loyalty").firstOrNull { it.getLong("id") == id }) { "Reward tidak tersedia." }
        val cost = reward.getInt("points_required")
        val used = chosen.filter { it.rewardId != id }.sumOf { it.cost.toLong() * it.quantity } + cost.toLong() * quantity
        require(quantity <= 999 && (existing != null || chosen.size < 50) && used <= order.points) { "Poin atau jumlah reward tidak mencukupi." }
        dao.saveReward(DraftReward(id, reward.getLong("product_id"), reward.getString("name"), cost, quantity))
    }

    suspend fun clear() = db.withTransaction { clearDraft() }

    private suspend fun clearDraft() {
        dao.clearLines()
        dao.clearDraftId()
        dao.clearOrder()
        dao.clearRewards()
    }

    suspend fun checkout(draftId: String, expected: List<DraftLine>, order: DraftOrder?, rewards: List<DraftReward>,
                         tender: Long, method: String): LocalSale = db.withTransaction {
        dao.sale(draftId)?.let { return@withTransaction it }
        check(dao.draftId()?.id == draftId && dao.draftOrder() == order && dao.draftRewards() == rewards) {
            "Keranjang telah berubah."
        }
        val scope = liveScope()
        val now = System.currentTimeMillis()
        val lines = dao.draft()
        require(lines.isNotEmpty() && expected == lines) { "Periksa ulang keranjang sebelum membayar." }
        if (order != null) {
            val latest = requireNotNull(rows("orders").find { it.getLong("id") == order.orderId }) { "Pesanan sudah tidak tersedia." }
            check(latest.getString("version") == order.version) { "Pesanan telah berubah. Muat ulang pesanan." }
            val required = latest.getJSONArray("items").objects().groupingBy { it.getLong("product_id") }
                .fold(0) { sum, item -> sum + item.getInt("qty") }
            check(required.all { (id, qty) -> lines.any { it.productId == id && it.quantity >= qty } }) {
                "Jumlah item pesanan asli harus dipenuhi."
            }
            val available = rows("loyalty").associateBy { it.getLong("id") }
            check(rewards.all {
                val option = available[it.rewardId]
                option != null && option.getInt("points_required") == it.cost && option.getLong("product_id") == it.productId
            } &&
                rewards.sumOf { it.cost.toLong() * it.quantity } <= latest.getInt("loyalty_points")) {
                "Reward atau saldo poin telah berubah."
            }
        }
        for (line in lines) {
            val product = requireNotNull(dao.product(line.productId)) { "${line.name} sudah tidak tersedia." }
            val fresh = newLine(product, line.quantity)
            check(fresh.unitMinor == line.unitMinor && (line.policyVersion.isEmpty() || fresh.policyVersion == line.policyVersion)
                && (line.policyVersion.isEmpty() || fresh.bomVersion == line.bomVersion)) {
                "Harga, stok atau BOM ${line.name} berubah. Masukkan ulang item sebelum membayar."
            }
        }
        val total = lines.fold(0L) { sum, line -> Math.addExact(sum, line.lineTotal) }
        require(tender in total..MAX_MINOR && (method == "cash" || ((method == "qris" || method == "gofood") && tender == total))) {
            "Metode pembayaran atau nominal tidak valid."
        }
        val businessDate = Instant.ofEpochMilli(now).atZone(wib).toLocalDate().toString()
        val sale = LocalSale(draftId, "POS-" + draftId.replace("-", "").uppercase(Locale.ROOT), scope.branchId, scope.cashierId,
            scope.cashierName, now, businessDate, total, tender, paymentMethod = method, branchName = scope.branchName)
        dao.addSale(sale)
        dao.addSaleLines(lines.map { LocalSaleLine(draftId, it.productId, it.name, it.unitMinor, it.quantity) })
        dao.addSaleRewards(rewards.map { LocalSaleReward(draftId, it.rewardId, it.productId, it.name, it.cost, it.quantity) })
        val payloadLines = lines.map { line -> newLine(checkNotNull(dao.product(line.productId)), line.quantity).copy(name = line.name) }
        dao.enqueue(SaleOutbox(draftId, checkoutBody(sale, payloadLines, order, rewards)))
        dao.queuePrint(SalePrint(draftId))
        clearDraft()
        sale
    }

    suspend fun queueChange(sale: LocalSale, action: String, reason: String, items: List<LocalSaleLine>) = db.withTransaction {
        val scope = liveScope()
        check(scope.canEditSales && scope.branchId == sale.branchId && dao.outbox(sale.id)?.state == "ACKED"
            && dao.activeChanges(sale.id) == 0 && dao.sale(sale.id)?.returnedAt == null) { "Transaksi belum dapat dikoreksi." }
        require(reason.trim().length in 8..255 && action in listOf("return", "revise"))
        val id = UUID.randomUUID().toString()
        val json = JSONObject().put("operation_id", id).put("transaction_code", sale.currentCode ?: sale.receiptCode)
            .put("reason", reason.trim())
        if (action == "revise") {
            require(items.isNotEmpty() && items.all { it.quantity in 1..999 }) { "Jumlah item revisi harus valid." }
            json.put("items", JSONArray(items.map { JSONObject().put("product_id", it.productId).put("qty", it.quantity) }))
        }
        dao.enqueueChange(SaleChange(id, sale.id, scope.branchId, scope.cashierId, action, json.toString()))
    }

    suspend fun applyReport(branch: Long, data: JSONObject) = db.withTransaction {
        if (dao.scope()?.branchId != branch) return@withTransaction
        val date = data.getString("date")
        dao.saveSection(SyncSection("report:$branch:$date", data.getJSONObject("summary").toString()))
        for (sale in data.getJSONArray("sales").objects()) {
            val base = sale.getString("base_sale_code")
            dao.updateWebsiteVersion(base, branch, sale.getString("transaction_code"),
                sale.optString("returned_at").takeUnless { sale.isNull("returned_at") })
            if (sale.isNull("returned_at") && dao.acknowledgedSaleId(branch, base) != null) {
                dao.saveSection(SyncSection("sale:$branch:$base", sale.toString()))
            }
        }
        dao.deleteSection("needs_report:$branch:$date")
    }

    suspend fun removeInactiveSales(branch: Long, codes: List<String>) = db.withTransaction {
        if (dao.scope()?.branchId != branch) return@withTransaction
        for (code in codes) {
            val id = dao.acknowledgedSaleId(branch, code) ?: continue
            dao.deleteSaleChanges(id)
            dao.deleteSaleLines(id)
            dao.deleteSaleRewards(id)
            dao.deleteSalePrint(id)
            dao.deleteSaleOutbox(id)
            dao.deleteSale(id)
            dao.deleteSection("sale:$branch:$code")
        }
    }

    suspend fun acknowledge(sale: LocalSale, code: String, change: SaleChange? = null) = db.withTransaction {
        if (change == null) dao.recordSync(sale.id, "ACKED", code) else dao.recordChange(change.id, "ACKED", code)
        dao.saveSection(SyncSection("needs_report:${sale.branchId}:${sale.businessDate}", sale.businessDate))
    }

    suspend fun revisionLines(sale: LocalSale): List<LocalSaleLine> {
        val remote = dao.section("sale:${sale.branchId}:${sale.receiptCode}")?.let { JSONObject(it.json) }
            ?: return dao.saleLines(sale.id)
        check(remote.isNull("order_id")) { "Revisi pesanan dengan loyalty perlu ditangani di website." }
        return remote.getJSONArray("items").objects().map { row ->
            LocalSaleLine(sale.id, row.getLong("product_id"), row.getString("name"), row.getLong("unit_minor"), row.getInt("qty"))
        }
    }
}
