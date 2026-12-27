package id.my.hopenoodles.hopepos

import android.content.Context
import android.graphics.BitmapFactory
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val syncLock = Mutex()

private fun InputStream.readAtMost(limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (result.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - result.size()))
        if (count <= 0) break
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}

internal fun checkoutBody(sale: LocalSale, lines: List<DraftLine>, order: DraftOrder?, rewards: List<DraftReward>): String =
    JSONObject().put("sale_id", sale.id).put("branch_id", sale.branchId)
        .put("cashier_id", sale.cashierId).put("occurred_at", sale.occurredAt)
        .put("total_minor", sale.total).put("tender_minor", sale.tender).put("payment_method", sale.paymentMethod)
        .put("order_id", order?.orderId ?: 0).put("order_version", order?.version)
        .put("items", JSONArray(lines.map {
            JSONObject().put("product_id", it.productId).put("qty", it.quantity).put("unit_minor", it.unitMinor)
                .put("name", it.name).put("policy_version", it.policyVersion).put("bom_version", it.bomVersion)
        })).put("rewards", JSONArray(rewards.map {
            JSONObject().put("id", it.rewardId).put("product_id", it.productId).put("qty", it.quantity).put("points_required", it.cost)
        })).toString()

internal class DeviceGrant(context: Context) {
    private val prefs = context.getSharedPreferences("pos_device_grant", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun deviceId(): String = synchronized(lock) {
        prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("device_id", it).commit())
        }
    }

    fun setToken(scope: CheckoutScope, value: String) = synchronized(lock) {
        val key = keyStore.getKey(KEY, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val suffix = "${scope.branchId}:${scope.cashierId}"
        check(prefs.edit().putString("iv:$suffix", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("token:$suffix", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
    }

    fun clearToken(scope: CheckoutScope) = synchronized(lock) {
        val suffix = "${scope.branchId}:${scope.cashierId}"
        prefs.edit().remove("iv:$suffix").remove("token:$suffix").apply()
    }

    fun token(scope: CheckoutScope): String? = synchronized(lock) {
        val suffix = "${scope.branchId}:${scope.cashierId}"
        val value = prefs.getString("token:$suffix", null) ?: return@synchronized null
        val iv = prefs.getString("iv:$suffix", null) ?: return@synchronized null
        val key = keyStore.getKey(KEY, null) as? SecretKey ?: return@synchronized null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(value, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    private companion object {
        const val KEY = "hope_pos_device_grant_v1"
        val lock = Any()
    }
}


internal class PosApi(private val device: DeviceGrant) {
    suspend fun login(username: String, password: String, repository: PosRepository) = syncLock.withLock {
        val body = JSONObject().put("device_id", device.deviceId()).put("username", username).put("password", password)
        val (status, result) = post("login", body.toString(), null)
        if (status != 200) error(when (result.optString("error")) {
            "POS_DISABLED" -> "Server POS Android belum diaktifkan."
            "LOGIN_RATE_LIMIT" -> "Terlalu banyak percobaan. Coba lagi nanti."
            "DEVICE_NOT_ENROLLED", "OPERATOR_NOT_ENROLLED" -> "Perangkat atau kasir belum didaftarkan di server."
            "INVALID_CREDENTIALS" -> "Nama pengguna atau password salah."
            else -> "Server POS tidak dapat membuka sesi (HTTP $status)."
        })
        val serverMillis = result.getLong("server_time") * 1000
        check(kotlin.math.abs(System.currentTimeMillis() - serverMillis) < 5_000) {
            "Aktifkan waktu otomatis perangkat, lalu masuk kembali."
        }
        val scope = CheckoutScope(cashierId = result.getLong("cashier_id"), cashierName = result.getString("cashier_name"),
            branchId = result.getLong("branch_id"), branchName = result.getString("branch_name"),
            validUntilMillis = result.getLong("offline_until") * 1000, canEditSales = result.optBoolean("can_edit_sales"))
        val token = result.getString("token")
        val (syncStatus, snapshot) = post("initial", "{}", token)
        check(syncStatus == 200) { "Sinkronisasi awal gagal (HTTP $syncStatus)." }
        device.setToken(scope, token)
        repository.applySync(snapshot, scope, signIn = true)
    }

    suspend fun post(action: String, body: String, token: String?): Pair<Int, JSONObject> =
        withContext(Dispatchers.IO) {
            val requestBody = body.toRequestBody(json)
            val request = Request.Builder().url("${BuildConfig.POS_BASE_URL}/api/pos_android.php?action=$action")
                .header("Accept", "application/json").post(requestBody)
            if (token != null) request.header("Authorization", "Bearer $token").header("X-POS-Device", device.deviceId())
            client.newCall(request.build()).execute().use { response ->
                val payload = try {
                    JSONObject(response.body?.string().orEmpty())
                } catch (_: JSONException) {
                    if (response.isSuccessful) throw IOException("Respons server POS tidak valid.")
                    JSONObject()
                }
                response.code to payload
            }
        }

    suspend fun cacheImages(context: Context, dao: PosDao): Boolean = withContext(Dispatchers.IO) {
        val base = BuildConfig.POS_BASE_URL.toHttpUrl()
        val directory = File(context.filesDir, "catalog-images").apply { mkdirs() }
        var complete = true
        for (product in dao.missingImages()) {
            val version = product.imageVersion
            val url = base.resolve(product.imageUrl)
            if (url == null || url.scheme != "https" || url.host != base.host || url.port != base.port ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || !version.matches(Regex("[0-9a-f]{64}"))) {
                continue
            }
            val file = File(directory, version)
            if (!file.isFile) {
                val stage = File.createTempFile("catalog-", ".part", directory)
                try {
                    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("Gambar HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Gambar kosong")
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        val bytes = body.byteStream().use { it.readAtMost(8 * 1024 * 1024 + 1) }
                        if (bytes.size > 8 * 1024 * 1024) throw IOException("Gambar terlalu besar")
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Gambar tidak valid")
                        stage.writeBytes(bytes)
                        if (!stage.renameTo(file) && !file.exists()) throw IOException("Gambar tidak dapat disimpan")
                    }
                } catch (_: IOException) {
                    complete = false
                    continue
                } finally {
                    stage.delete()
                }
            }
            dao.setImage(product.id, version, file.absolutePath)
        }
        complete
    }

    private companion object {
        val json = "application/json; charset=utf-8".toMediaType()
        val client = OkHttpClient.Builder().followRedirects(false).callTimeout(25, TimeUnit.SECONDS).build()
    }
}

private suspend fun pushSales(repository: PosRepository, scope: CheckoutScope, api: PosApi, token: String): Boolean {
    val dao = repository.dao
    for (entry in dao.pending(scope.cashierId, scope.branchId)) {
        val sale = checkNotNull(dao.sale(entry.saleId))
        val (status, response) = api.post("checkout", entry.body, token)
        when {
            status == 200 -> {
                val code = response.optString("transaction_code")
                if (response.optString("sale_id") != entry.saleId || code.isBlank()) return false
                repository.acknowledge(sale, code)
            }
            status == 401 -> { repository.requireRenewal(scope); return false }
            status in 400..499 && status != 429 -> dao.recordSync(entry.saleId, "CONFLICT", response.optString("error", "HTTP $status"))
            else -> return false
        }
    }
    for (change in dao.pendingChanges(scope.cashierId, scope.branchId)) {
        val (status, result) = api.post(change.action, change.body, token)
        when {
            status == 200 -> {
                val code = result.optString("transaction_code")
                if (result.optString("operation_id") != change.id || code.isBlank()) return false
                repository.acknowledge(checkNotNull(dao.sale(change.saleId)), code, change)
            }
            status == 401 -> { repository.requireRenewal(scope); return false }
            status in 400..499 && status != 429 -> dao.recordChange(change.id, "CONFLICT", result.optString("error", "HTTP $status"))
            else -> return false
        }
    }
    return true
}

internal suspend fun closingReport(repository: PosRepository, grant: DeviceGrant): JSONObject = syncLock.withLock {
    val dao = repository.dao
    val scope = dao.scope() ?: error("Masuk sebagai kasir terlebih dahulu.")
    repository.requireEmptyCart()
    val token = grant.token(scope) ?: error("Masuk ulang sebelum tutup kasir.")
    val api = PosApi(grant)
    val date = LocalDate.now(wib).toString()
    dao.retryQrisProofConflicts(scope.cashierId, scope.branchId)
    do {
        check(pushSales(repository, scope, api, token)) {
            "Sinkronisasi transaksi gagal. Periksa koneksi atau masuk ulang."
        }
    } while (dao.pending(scope.cashierId, scope.branchId).isNotEmpty() ||
        dao.pendingChanges(scope.cashierId, scope.branchId).isNotEmpty())
    check(!dao.hasUnconfirmedSales(scope.cashierId, scope.branchId)) {
        "Ada transaksi atau koreksi yang belum diterima website. Periksa Riwayat Transaksi."
    }
    val (status, report) = api.post("report", JSONObject().put("date", date).toString(), token)
    if (status == 401) repository.requireRenewal(scope)
    check(status == 200 && report.optString("date") == date) { "Rekap website belum dapat dimuat." }
    repository.applyReport(scope.branchId, report)
    report
}

internal suspend fun signOut(repository: PosRepository, grant: DeviceGrant) = syncLock.withLock {
    val scope = repository.dao.scope()
    repository.signOut()
    if (scope != null) grant.clearToken(scope)
}

private suspend fun pushOpname(dao: PosDao, scope: CheckoutScope, api: PosApi, token: String): Boolean {
    val key = scope.opnameKey()
    val record = dao.section(key)?.let { JSONObject(it.json) } ?: return true
    if (record.optString("status") != "PENDING") return true
    val payload = record.getString("payload")
    val (status, response) = api.post("stock_opname", payload, token)
    if (status == 200 && response.optString("report_id") == JSONObject(payload).getString("report_id")) {
        dao.saveSection(SyncSection(key, record.put("status", "SYNCED").toString()))
        return true
    }
    if (status == 422 || (status == 409 && response.optString("error") == "PRODUCT_POLICY_CONFLICT")) {
        dao.saveSection(SyncSection(key, record.put("status", "REJECTED").toString()))
        return true
    }
    return false
}

class PosSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = syncLock.withLock {
        try {
            synchronize()
        } catch (_: IOException) {
            Result.retry()
        } catch (_: JSONException) {
            Result.retry()
        }
    }

    private suspend fun synchronize(): Result {
        val repository = PosRepository(PosDatabase.open(applicationContext))
        val dao = repository.dao
        val scope = dao.scope() ?: return Result.success()
        val grant = DeviceGrant(applicationContext)
        val token = try {
            grant.token(scope)
        } catch (_: java.security.GeneralSecurityException) {
            null
        } ?: run {
            repository.requireRenewal(scope)
            return Result.success()
        }
        val api = PosApi(grant)
        val days = mutableSetOf(LocalDate.now(wib).toString())
        dao.retryQrisProofConflicts(scope.cashierId, scope.branchId)
        if (!pushSales(repository, scope, api, token)) {
            return if (dao.scope() != scope) Result.success() else Result.retry()
        }

        val cursor = dao.section("cursor")?.json?.toLongOrNull()
        var (status, snapshot) = if (cursor == null) api.post("initial", "{}", token)
            else api.post("delta", JSONObject().put("cursor", cursor).toString(), token)
        if (status == 409 && snapshot.optString("error") == "SYNC_RESET_REQUIRED") {
            val initial = api.post("initial", "{}", token)
            status = initial.first
            snapshot = initial.second
        }
        if (status == 401) { repository.requireRenewal(scope); return Result.success() }
        if (status != 200) return Result.retry()
        repository.applySync(snapshot, scope)

        inputData.getString("report_date")?.let { days += it }
        days += dao.reportDates("needs_report:${scope.branchId}:%")
        for (date in days) {
            val (reportStatus, report) = api.post("report", JSONObject().put("date", date).toString(), token)
            if (reportStatus == 401) { repository.requireRenewal(scope); return Result.success() }
            if (reportStatus != 200) return Result.retry()
            repository.applyReport(scope.branchId, report)
        }
        for (codes in dao.acknowledgedReceipts(scope.branchId).chunked(100)) {
            val body = JSONObject().put("receipt_codes", JSONArray(codes)).toString()
            val (reconcileStatus, result) = api.post("reconcile_sales", body, token)
            if (reconcileStatus == 401) { repository.requireRenewal(scope); return Result.success() }
            if (reconcileStatus != 200) {
                if (result.optString("error") == "UNKNOWN_ACTION") break
                return Result.retry()
            }
            val inactive = result.getJSONArray("inactive_receipt_codes")
            val inactiveCodes = (0 until inactive.length()).map(inactive::getString)
            if (!codes.containsAll(inactiveCodes)) return Result.retry()
            repository.removeInactiveSales(scope.branchId, inactiveCodes)
        }

        val imagesReady = api.cacheImages(applicationContext, dao)
        val opnameReady = pushOpname(dao, scope, api, token)
        val drained = dao.pending(scope.cashierId, scope.branchId).isEmpty()
            && dao.pendingChanges(scope.cashierId, scope.branchId).isEmpty()
            && dao.reportDates("needs_report:${scope.branchId}:%").isEmpty()
        return if (imagesReady && drained && opnameReady) Result.success() else Result.retry()
    }

    companion object {
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        internal fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "pos-periodic-sync", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PosSyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).build(),
            )
        }

        internal fun sync(context: Context, date: String? = null) {
            val request = OneTimeWorkRequestBuilder<PosSyncWorker>().setConstraints(network)
            if (date != null) request.setInputData(androidx.work.workDataOf("report_date" to date))
            WorkManager.getInstance(context).enqueueUniqueWork(
                if (date == null) "pos-foreground-sync" else "pos-report-$date", ExistingWorkPolicy.KEEP, request.build(),
            )
        }
    }
}
