package com.erisdor.gnotes.ui.settings

import com.erisdor.gnotes.data.GnotesException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLException

class ServerLogicTest {
    @Test fun connectDoesNotSaveWhenTheTestFails() = runBlocking {
        var saved = false
        val err = connectThenSave({ Result.failure(GnotesException("no", status = 404)) }, { saved = true })
        assertFalse(saved); assertEquals("That address isn't a gnotes server.", err)
    }

    @Test fun connectSavesOnlyAfterAPass() = runBlocking {
        var saved = false
        assertNull(connectThenSave({ Result.success(Unit) }, { saved = true })); assertTrue(saved)
    }

    @Test fun aThrowingCheckIsAFailureToo() = runBlocking {
        var saved = false
        val err = connectThenSave({ throw IOException("down") }, { saved = true })
        assertFalse(saved); assertEquals("Can't reach the server. Check the address.", err)
    }

    @Test fun errorLinesAreOneSentenceEach() {
        assertEquals("Secure connection failed.", ServerErrors.describe(SSLException("x")))
        assertEquals("Wrong username or password.", ServerErrors.describe(GnotesException("x", status = 401)))
        assertEquals("That key was refused.", ServerErrors.describe(GnotesException("x", status = 403), ServerErrors.Refused.Key))
    }
}
