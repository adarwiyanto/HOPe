package id.my.hopenoodles.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@RunWith(AndroidJUnit4::class)
class AdminCredentialTest {
    @Test
    fun sixDigitPinChangeAndPersistentRateLimit() = withFixture { fixture ->
        val verifier = fixture.credential()
        val initial = "052746".toCharArray()
        val replacement = "104739".toCharArray()
        val incorrect = "970131".toCharArray()
        try {
            assertFalse(verifier.configured)
            try {
                verifier.enrollPin("01234".toCharArray())
                fail("A short PIN must be rejected")
            } catch (_: IllegalArgumentException) {
                assertFalse(verifier.configured)
            }
            assertFalse(isAdminPin("12345a"))
            assertFalse(isAdminPin("１２３４５６"))
            verifier.enrollPin(initial)
            assertTrue(fixture.credential().verify(initial))
            assertFalse(verifier.needsPinMigration)
            verifier.replaceWithPin(initial, replacement)
            assertFalse(verifier.verify(initial))
            assertTrue(verifier.verify(replacement))
            repeat(3) { assertFalse(verifier.verify(incorrect)) }
            try {
                fixture.credential().verify(replacement)
                fail("The persisted retry delay must apply to a new verifier instance.")
            } catch (error: IllegalStateException) {
                assertTrue(error.message.orEmpty().startsWith("Coba lagi dalam"))
            }
        } finally {
            initial.fill('\u0000')
            replacement.fill('\u0000')
            incorrect.fill('\u0000')
        }
    }

    @Test
    fun legacyPasswordMustBeVerifiedBeforeMigration() = withFixture { fixture ->
        val legacy = UUID.randomUUID().toString().toCharArray()
        val incorrect = UUID.randomUUID().toString().toCharArray()
        val pin = "014867".toCharArray()
        try {
            fixture.installLegacyVerifier(legacy)
            val verifier = fixture.credential()
            assertTrue(verifier.configured)
            assertTrue(verifier.needsPinMigration)
            try {
                verifier.replaceWithPin(incorrect, pin)
                fail("A legacy password must be verified before replacing it.")
            } catch (_: IllegalStateException) {
                assertTrue(fixture.credential().needsPinMigration)
            }
            verifier.replaceWithPin(legacy, pin)
            val reopened = fixture.credential()
            assertFalse(reopened.needsPinMigration)
            assertFalse(reopened.verify(legacy))
            assertTrue(reopened.verify(pin))
        } finally {
            legacy.fill('\u0000')
            incorrect.fill('\u0000')
            pin.fill('\u0000')
        }
    }

    private fun withFixture(test: (Fixture) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "credential_test_${UUID.randomUUID()}"
        val prefs = target.getSharedPreferences(key, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        }
        try {
            test(Fixture(context, prefs, key))
        } finally {
            target.deleteSharedPreferences(key)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(key)
        }
    }

    private class Fixture(val context: Context, val prefs: SharedPreferences, val key: String) {
        fun credential() = AdminCredential(context, key)

        fun installLegacyVerifier(password: CharArray) {
            val salt = ByteArray(32).also(SecureRandom()::nextBytes)
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(key, KeyProperties.PURPOSE_SIGN).build())
            val secret = generator.generateKey()
            val spec = PBEKeySpec(password, salt, 600_000, 256)
            val derived = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
            val verifier = try {
                Mac.getInstance("HmacSHA256").apply { init(secret) }.doFinal(derived)
            } finally {
                derived.fill(0)
            }
            check(prefs.edit().putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("verifier", Base64.encodeToString(verifier, Base64.NO_WRAP)).commit())
        }
    }
}
