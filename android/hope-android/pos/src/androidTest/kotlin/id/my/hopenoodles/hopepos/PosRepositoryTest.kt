package id.my.hopenoodles.hopepos

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PosRepositoryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private fun open(name: String) = Room.databaseBuilder(context, PosDatabase::class.java, name)
        .addMigrations(posMigration1To2).build()

    private inline fun <T> withDatabase(name: String, use: (PosDatabase) -> T): T {
        val db = open(name)
        return try { use(db) } finally { db.close() }
    }

    @Test
    fun completedCheckoutAndOutboxSurviveReopenAndDelta(): Unit = runBlocking {
        val name = "pos-test-${UUID.randomUUID()}.db"
        val scope = CheckoutScope(cashierId = 10, cashierName = "Kasir Uji", branchId = 2, branchName = "Cabang Uji",
            validUntilMillis = System.currentTimeMillis() + 60_000)
        try {
            val id = withDatabase(name) { db ->
                val repository = PosRepository(db)
                val product = JSONObject().put("id", 41).put("name", "Item Website").put("category", "Menu")
                    .put("unit_minor", 2800050).put("image_url", "").put("image_version", "").put("policy_version", "policy")
                repository.applySync(JSONObject().put("cursor", 1).put("full", true)
                    .put("products", JSONArray().put(product)).put("removed_product_ids", JSONArray()), scope, signIn = true)
                repository.changeQuantity(41, 2)
                val draft = checkNotNull(repository.dao.draftId())
                val lines = repository.dao.draft()
                val sale = repository.checkout(draft.id, lines, null, emptyList(), 6000000, "cash")
                assertEquals(5600100L, sale.total)
                assertEquals(sale, repository.checkout(draft.id, lines, null, emptyList(), 6000000, "cash"))
                sale.id
            }
            withDatabase(name) { db ->
                val repository = PosRepository(db)
                val dao = repository.dao
                repository.applySync(JSONObject().put("cursor", 2).put("full", false).put("products", JSONArray())
                    .put("removed_product_ids", JSONArray().put(41)), scope)
                assertNull(dao.product(41))
                assertEquals("Item Website", dao.saleLines(id).single().name)
                assertEquals(2L, checkNotNull(dao.sale(id)).branchId)
                val queued = dao.pending(10, 2).single()
                assertEquals(id, queued.saleId)
                assertEquals(5600100L, JSONObject(queued.body).getLong("total_minor"))
                dao.recordSync(id, "CONFLICT", "PRICE_CONFLICT")
                assertEquals("PRICE_CONFLICT", dao.outbox(id)?.serverCode)
                assertTrue(dao.pending(10, 2).isEmpty())
                assertEquals(5600100L, checkNotNull(dao.sale(id)).total)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun retriesProofConflictsAndRemovesOnlyAcknowledgedSales(): Unit = runBlocking {
        val name = "pos-reconcile-test-" + UUID.randomUUID() + ".db"
        try {
            withDatabase(name) { db ->
                val repository = PosRepository(db)
                val dao = repository.dao
                val scope = CheckoutScope(cashierId = 10, cashierName = "Kasir Uji", branchId = 2,
                    branchName = "Cabang Uji", validUntilMillis = Long.MAX_VALUE)
                dao.saveScope(scope)
                val sale = LocalSale("qris", "POS-" + "1".repeat(32), 2, 10, "Kasir Uji",
                    123456789, "2026-12-12", 100, 100, paymentMethod = "qris")
                val unsynced = sale.copy(id = "pending", receiptCode = "POS-" + "2".repeat(32))
                for (record in listOf(sale, unsynced)) {
                    dao.addSale(record)
                    dao.addSaleLines(listOf(LocalSaleLine(record.id, 41, "Mie", 100, 1)))
                    dao.enqueue(SaleOutbox(record.id, "{}"))
                    dao.queuePrint(SalePrint(record.id))
                }
                dao.recordSync(sale.id, "CONFLICT", "QRIS_PROOF_REQUIRED")
                dao.retryQrisProofConflicts(scope.cashierId, scope.branchId)
                assertEquals("{}", dao.outbox(sale.id)?.body)
                assertEquals("PENDING", dao.outbox(sale.id)?.state)
                repository.acknowledge(sale, sale.receiptCode)
                assertEquals(listOf(sale.receiptCode), dao.acknowledgedReceipts(scope.branchId))
                repository.removeInactiveSales(scope.branchId, listOf(sale.receiptCode, unsynced.receiptCode))
                assertNull(dao.sale(sale.id))
                assertNull(dao.outbox(sale.id))
                assertTrue(dao.saleLines(sale.id).isEmpty())
                assertEquals(unsynced, dao.sale(unsynced.id))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun pilotMigrationPreservesHistoricalLinesAndOutbox(): Unit = runBlocking {
        val name = "pos-migration-test-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            val schema = instrumentation.context.assets.open("id.my.hopenoodles.hopepos.PosDatabase/1.json")
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                schema.getJSONArray("entities").objects().forEach { entity ->
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                db.execSQL("INSERT INTO CheckoutScope VALUES (0,10,'Kasir Uji',2,'Cabang Uji',9999999999999,0)")
                db.execSQL("INSERT INTO CatalogProduct VALUES (41,'Pilot','41','Menu','',100,1)")
                db.execSQL("INSERT INTO LocalSale VALUES ('receipt','POS-OLD',2,10,'Kasir Uji',123456789,'2026-12-12',100,100,0)")
                db.execSQL("INSERT INTO LocalSaleLine VALUES ('receipt',41,'Nama Lama',100,1)")
                db.execSQL("INSERT INTO SaleOutbox VALUES ('receipt','{}','PENDING',NULL)")
                db.version = 1
            }
            withDatabase(name) { db ->
                val dao = db.dao()
                assertNull(dao.product(41))
                assertEquals(0L, dao.scope()?.validUntilMillis)
                assertEquals("Nama Lama", dao.saleLines("receipt").single().name)
                assertEquals("{}", dao.pending(10, 2).single().body)
                assertEquals("cash", dao.sale("receipt")?.paymentMethod)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
