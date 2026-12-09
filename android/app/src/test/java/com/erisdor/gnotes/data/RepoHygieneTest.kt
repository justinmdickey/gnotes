package com.erisdor.gnotes.data

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The repo is public: no addresses, keys or release secrets in the app's sources. */
class RepoHygieneTest {
    private fun dir(p: String) = File(p).takeIf { it.isDirectory } ?: File("../$p")
    private val src get() = dir("app/src/main").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml") }.toList()

    @Test fun noPrivateAddressesInSources() {
        val ip = Regex("""\b(192\.168|10\.(?!0\.2\.2)\d+|172\.(1[6-9]|2\d|3[01]))\.\d+\.\d+|\b100\.\d+\.\d+\.\d+""")
        val bad = src.filter { ip.containsMatchIn(it.readText()) }
        assertTrue("addresses in $bad", bad.isEmpty())
    }

    @Test fun noTokensInSources() {
        val bad = src.filter { Regex("gnk_[A-Za-z0-9]{10,}").containsMatchIn(it.readText()) }
        assertTrue("keys in $bad", bad.isEmpty())
    }

    @Test fun manifestKeepsBackupOff() {
        val m = File(dir("app/src/main"), "AndroidManifest.xml").readText()
        assertTrue(m.contains("""android:allowBackup="false""""))
        assertTrue(m.contains("data_extraction_rules"))
    }
}
