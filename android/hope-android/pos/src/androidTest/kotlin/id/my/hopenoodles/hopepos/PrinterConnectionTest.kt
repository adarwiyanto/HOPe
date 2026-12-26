package id.my.hopenoodles.hopepos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrinterConnectionTest {
    @Test
    fun connectAndSelectPairedPrinter(): Unit = runBlocking {
        val address = InstrumentationRegistry.getArguments().getString("printerAddress").orEmpty()
        assumeTrue("Pass printerAddress explicitly to run the physical connection test.", address.isNotBlank())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val printer = PosPrinter(context, PosDatabase.open(context).dao())
        printer.select(address)
        assertEquals(address, printer.address())
    }
}
