package com.erisdor.gnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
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

    /** The workflows sit above android/; a build host that only receives android/ skips these checks (CI sees the whole repo). */
    private fun workflow(name: String): String {
        val f = File(".").absoluteFile.let { cwd -> generateSequence(cwd) { it.parentFile }.take(4).map { File(it, ".forgejo/workflows/$name") }.firstOrNull { it.isFile } }
        Assume.assumeTrue("no .forgejo/workflows next to android/", f != null)
        return f!!.readText()
    }

    @Test fun androidTagsAndServerTagsDoNotCross() {
        // docker-build.yml fires on `v*.*.*`, which does not match `android-v0.1.0` (a glob anchors at the start of the tag).
        assertTrue(workflow("docker-build.yml").contains("""tags: ["v*.*.*"]"""))
        assertTrue(workflow("android-release.yml").contains("""tags: ["android-v*.*.*"]"""))
        assertFalse(workflow("android-ci.yml").contains("tags:"))
    }

    @Test fun releaseSecretsReachOnlyTwoSteps() {
        val w = workflow("android-release.yml")
        val steps = w.split(Regex("""\n      - """)).filter { it.contains("secrets.ANDROID_KEYSTORE") }
        assertEquals("steps that see the signing secrets", 2, steps.size)
        assertFalse(w.contains("set -x"))
        assertTrue(w.contains("rm -f \"\$KS\""))
    }

    @Test fun noKeystoreInTheTree() {
        val bad = File(".").absoluteFile.parentFile!!.walkTopDown().onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && it.extension in setOf("jks", "keystore", "p12") }.toList()
        assertTrue("keystores in $bad", bad.isEmpty())
    }
}
