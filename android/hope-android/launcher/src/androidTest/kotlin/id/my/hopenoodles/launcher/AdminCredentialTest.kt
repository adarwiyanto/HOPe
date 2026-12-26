package id.my.hopenoodles.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AdminCredentialTest {
    @Test
    fun passwordChangeAndPersistentRateLimit() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "credential_test_${UUID.randomUUID()}"
        val fixture = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                target.getSharedPreferences(fixtureName, mode)

            private val fixtureName = name
        }
        val initial = UUID.randomUUID().toString().toCharArray()
        val replacement = UUID.randomUUID().toString().toCharArray()
        val incorrect = UUID.randomUUID().toString().toCharArray()
        try {
            val verifier = AdminCredential(fixture)
            assertFalse(verifier.configured)
            verifier.enroll(initial)
            assertTrue(AdminCredential(fixture).verify(initial))
            verifier.change(initial, replacement)
            assertFalse(verifier.verify(initial))
            assertTrue(verifier.verify(replacement))
            repeat(3) { assertFalse(verifier.verify(incorrect)) }
            try {
                AdminCredential(fixture).verify(replacement)
                fail("The persisted retry delay must apply to a new verifier instance.")
            } catch (error: IllegalStateException) {
                assertTrue(error.message.orEmpty().startsWith("Coba lagi dalam"))
            }
        } finally {
            initial.fill('\u0000')
            replacement.fill('\u0000')
            incorrect.fill('\u0000')
            target.deleteSharedPreferences(name)
        }
    }
}
