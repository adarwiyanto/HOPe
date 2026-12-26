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

internal class AdminCredential(context: Context) {
    private val prefs = context.getSharedPreferences("admin_verifier", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    val configured: Boolean get() = prefs.contains("verifier")

    @Synchronized
    fun enroll(password: CharArray) {
        check(!configured)
        save(password)
    }

    @Synchronized
    fun change(current: CharArray, replacement: CharArray) {
        check(verify(current)) { "Password saat ini salah." }
        save(replacement)
    }

    @Synchronized
    fun verify(password: CharArray): Boolean {
        val remaining = if (bootCount >= 0 && bootCount == prefs.getInt("boot_count", -1)) {
            prefs.getLong("elapsed_until", 0L) - SystemClock.elapsedRealtime()
        } else {
            (prefs.getLong("wall_until", 0L) - System.currentTimeMillis()).coerceAtMost(MAX_DELAY)
        }
        check(remaining <= 0) { "Coba lagi dalam ${(remaining + 999) / 1000} detik." }
        if (!configured) return false
        val salt = Base64.decode(checkNotNull(prefs.getString("salt", null)), Base64.NO_WRAP)
        val expected = Base64.decode(checkNotNull(prefs.getString("verifier", null)), Base64.NO_WRAP)
        val valid = MessageDigest.isEqual(expected, verifier(password, salt, false))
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

    private fun save(password: CharArray) {
        require(password.size in 10..128) { "Gunakan password 10–128 karakter." }
        val salt = ByteArray(32).also(SecureRandom()::nextBytes)
        val verifier = verifier(password, salt, true)
        check(prefs.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("verifier", Base64.encodeToString(verifier, Base64.NO_WRAP))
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
            val key = keyStore.getKey(KEY, null) as? SecretKey ?: run {
                check(allowNewKey && !configured) { "Kunci administrator tidak tersedia." }
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
                generator.init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN).build())
                generator.generateKey()
            }
            return Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(derived)
        } finally {
            derived.fill(0)
        }
    }

    private companion object {
        const val KEY = "hope_admin_verifier_v1"
        const val MAX_DELAY = 300_000L
    }
}
