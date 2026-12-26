package id.my.hopenoodles.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

internal const val ADMIN_PIN_LENGTH = 6

internal fun isAdminPin(input: CharSequence): Boolean =
    input.length == ADMIN_PIN_LENGTH && input.all { it in '0'..'9' }

internal class AdminCredential(context: Context, private val keyAlias: String = "hope_admin_verifier_v1") {
    private val prefs = context.getSharedPreferences("admin_verifier", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    val configured: Boolean get() = prefs.contains("verifier")
    val needsPinMigration: Boolean get() = configured && prefs.getString("credential_type", null) != PIN_TYPE

    @Synchronized
    fun enrollPin(pin: CharArray) {
        check(!configured)
        savePin(pin)
    }

    @Synchronized
    fun replaceWithPin(current: CharArray, replacement: CharArray) {
        require(replacement.size == ADMIN_PIN_LENGTH && replacement.all { it in '0'..'9' }) {
            "PIN harus terdiri dari 6 angka."
        }
        val legacy = needsPinMigration
        check(verify(current)) { if (legacy) "Password lama salah." else "PIN saat ini salah." }
        savePin(replacement)
    }

    @Synchronized
    fun verify(input: CharArray): Boolean {
        val remaining = if (bootCount >= 0 && bootCount == prefs.getInt("boot_count", -1)) {
            prefs.getLong("elapsed_until", 0L) - SystemClock.elapsedRealtime()
        } else {
            (prefs.getLong("wall_until", 0L) - System.currentTimeMillis()).coerceAtMost(MAX_DELAY)
        }
        check(remaining <= 0) { "Coba lagi dalam ${(remaining + 999) / 1000} detik." }
        if (!configured) return false
        val salt = Base64.decode(checkNotNull(prefs.getString("salt", null)), Base64.NO_WRAP)
        val expected = Base64.decode(checkNotNull(prefs.getString("verifier", null)), Base64.NO_WRAP)
        val valid = (needsPinMigration || (input.size == ADMIN_PIN_LENGTH && input.all { it in '0'..'9' })) &&
            MessageDigest.isEqual(expected, verifier(input, salt, false))
        val update = prefs.edit()
        if (valid) {
            update.remove("failures").remove("elapsed_until").remove("wall_until").remove("boot_count")
        } else {
            val failures = (prefs.getInt("failures", 0) + 1).coerceAtMost(12)
            val delay = if (failures < 3) 0L else (1_000L shl failures).coerceAtMost(MAX_DELAY)
            update.putInt("failures", failures)
                .putInt("boot_count", bootCount)
                .putLong("elapsed_until", SystemClock.elapsedRealtime() + delay)
                .putLong("wall_until", System.currentTimeMillis() + delay)
        }
        check(update.commit())
        return valid
    }

    private fun savePin(pin: CharArray) {
        require(pin.size == ADMIN_PIN_LENGTH && pin.all { it in '0'..'9' }) { "PIN harus terdiri dari 6 angka." }
        val salt = ByteArray(32).also(SecureRandom()::nextBytes)
        val verifier = verifier(pin, salt, true)
        check(prefs.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("verifier", Base64.encodeToString(verifier, Base64.NO_WRAP))
            .putString("credential_type", PIN_TYPE)
            .remove("failures").remove("elapsed_until").remove("wall_until").remove("boot_count").commit())
    }

    private fun verifier(password: CharArray, salt: ByteArray, allowNewKey: Boolean): ByteArray {
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        val derived = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        try {
            val key = keyStore.getKey(keyAlias, null) as? SecretKey ?: run {
                check(allowNewKey && !configured) { "Kunci administrator tidak tersedia." }
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
                generator.init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_SIGN).build())
                generator.generateKey()
            }
            return Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(derived)
        } finally {
            derived.fill(0)
        }
    }

    private companion object {
        const val PIN_TYPE = "pin6"
        const val MAX_DELAY = 300_000L
    }
}
