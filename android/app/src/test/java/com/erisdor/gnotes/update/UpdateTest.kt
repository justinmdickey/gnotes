package com.erisdor.gnotes.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

private fun release(tag: String, apk: String? = null, sha: Boolean = true, pre: Boolean = false, draft: Boolean = false, host: String = "http://h") =
    buildString {
        append("""{"tag_name":"$tag","draft":$draft,"prerelease":$pre,"body":"notes for $tag","assets":[""")
        val name = apk ?: "gnotes-${tag.removePrefix("android-v").removePrefix("v")}.apk"
        append("""{"name":"$name","size":5,"browser_download_url":"$host/dl/$name"}""")
        if (sha) append(""",{"name":"$name.sha256","size":90,"browser_download_url":"$host/dl/$name.sha256"}""")
        append("]}")
    }

class ReleaseParserTest {
    @Test fun picksNewestAndroidReleaseAndIgnoresServerTags() {
        val list = "[" + listOf(release("v9.9.9"), release("android-v0.1.0"), release("android-v0.2.0"), release("android-v0.1.5")).joinToString(",") + "]"
        val r = ReleaseParser.parseList(list)!!
        assertEquals("android-v0.2.0", r.tag); assertEquals("0.2.0", r.version)
        assertEquals("gnotes-0.2.0.apk", r.apkName); assertNotNull(r.sha256Url); assertEquals("notes for android-v0.2.0", r.notes)
    }

    @Test fun skipsDraftPrereleaseAndMissingApk() {
        assertNull(ReleaseParser.parseList("[" + release("android-v1.0.0", draft = true) + "," + release("android-v1.1.0", pre = true) + "]"))
        assertNull(ReleaseParser.parseList("[" + release("android-v1.0.0", apk = "other.zip") + "]"))
    }

    @Test fun noReleasesOrGarbageIsNull() {
        assertNull(ReleaseParser.parseList("[]")); assertNull(ReleaseParser.parseList("nope")); assertNull(ReleaseParser.parseList("{}"))
    }

    @Test fun missingShaIsKeptAsNull() {
        assertNull(ReleaseParser.parseList("[" + release("android-v1.0.0", sha = false) + "]")!!.sha256Url)
    }
}

class VersionsAndChecksumTest {
    @Test fun versionOrder() {
        assertTrue(Versions.isNewer("0.1.1", "0.1.0")); assertTrue(Versions.isNewer("0.2.0", "0.1.9")); assertTrue(Versions.isNewer("1.0.0", "0.9.9"))
        assertFalse(Versions.isNewer("0.1.0", "0.1.0")); assertFalse(Versions.isNewer("0.1.0", "0.1.0-dev")); assertFalse(Versions.isNewer("x", "0.1.0"))
        assertTrue(Versions.isNewer("0.1.0", "0.0.0-dev"))
    }

    @Test fun checksumFormats() {
        val h = "a".repeat(64)
        assertEquals(h, Checksum.parse("$h  gnotes-0.1.0.apk\n", "gnotes-0.1.0.apk"))
        assertEquals(h, Checksum.parse(h, "gnotes-0.1.0.apk"))
        assertNull(Checksum.parse("$h  other.apk", "gnotes-0.1.0.apk")); assertNull(Checksum.parse("zz", "x"))
    }
}

class ForgejoUpdateSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var source: ForgejoUpdateSource
    private var token: String? = null
    @get:Rule val tmp = TemporaryFolder()

    @Before fun up() {
        server = MockWebServer().apply { start() }
        source = ForgejoUpdateSource(OkHttpClient(), token = { token }, baseUrl = server.url("/").toString(), repo = "justin/gnotes", requireHttps = false)
    }
    @After fun down() { server.close() }

    private fun host() = server.url("/").toString().trimEnd('/')
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun info(bytes: ByteArray, shaText: String): ReleaseInfo {
        server.enqueue(MockResponse.Builder().body("[" + release("android-v0.2.0", host = host()).replace("\"size\":5", "\"size\":${bytes.size}") + "]").build())
        return kotlinx.coroutines.runBlocking { source.latest()!! }.also {
            server.takeRequest()
            server.enqueue(MockResponse.Builder().body(shaText).build())
            server.enqueue(MockResponse.Builder().body(okio.Buffer().write(bytes)).build())
        }
    }

    @Test fun latestAsksForReleasesWithoutCredentials() = runTest {
        server.enqueue(MockResponse.Builder().body("[]").build())
        assertNull(source.latest())
        val req = server.takeRequest()
        assertEquals("/api/v1/repos/justin/gnotes/releases", req.url.encodedPath)
        assertNull(req.headers["Authorization"])
    }

    @Test fun tokenIsSentWhenThereIsOneAndOnlyToTheReleaseHost() = runTest {
        token = "t0k"
        server.enqueue(MockResponse.Builder().body("[]").build())
        source.latest()
        assertEquals("token t0k", server.takeRequest().headers["Authorization"])
        val i = ReleaseInfo("android-v0.2.0", "0.2.0", "gnotes-0.2.0.apk", "http://evil.example:1/a.apk", 5, "http://evil.example:1/a.sha256", "")
        runCatching { source.download(i, tmp.newFolder("u")) { _, _ -> } }
        assertEquals(1, server.requestCount)
    }

    @Test fun statusCodes() = runTest {
        for ((code, kind) in listOf(401 to UpdateException.Kind.Auth, 403 to UpdateException.Kind.Auth, 404 to UpdateException.Kind.Network, 500 to UpdateException.Kind.Network)) {
            server.enqueue(MockResponse.Builder().code(code).build())
            val e = runCatching { source.latest() }.exceptionOrNull() as UpdateException
            assertEquals(kind, e.kind); assertEquals("The update server answered $code", e.message)
        }
        server.enqueue(MockResponse.Builder().code(429).build())
        assertEquals("Too many checks. Try again later", runCatching { source.latest() }.exceptionOrNull()!!.message)
    }

    @Test fun redirectsAreNeverFollowedDownToHttp() {
        assertFalse(ForgejoUpdateSource(OkHttpClient(), token = { null }).http.followSslRedirects)
    }

    @Test fun anUnreachableServerSaysSoInPlainWords() = runTest {
        server.close()
        assertEquals("Can't reach the update server", runCatching { source.latest() }.exceptionOrNull()!!.message)
    }

    @Test fun downloadsAndVerifies() = runTest {
        val bytes = "hello".toByteArray()
        val i = info(bytes, sha(bytes) + "  gnotes-0.2.0.apk\n")
        val f = source.download(i, tmp.newFolder("u")) { _, _ -> }
        assertEquals("hello", f.readText())
    }

    @Test fun checksumMismatchDeletesTheFile() = runTest {
        val bytes = "hello".toByteArray()
        val dir = tmp.newFolder("u")
        val i = info(bytes, "b".repeat(64) + "  gnotes-0.2.0.apk\n")
        val e = runCatching { source.download(i, dir) { _, _ -> } }.exceptionOrNull() as UpdateException
        assertEquals(UpdateException.Kind.ChecksumMismatch, e.kind); assertEquals("The download was damaged, so it was deleted", e.message); assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun sizeMismatchIsRefused() = runTest {
        val i = info("hello".toByteArray(), "a".repeat(64)).copy(apkSize = 99)
        val e = runCatching { source.download(i, tmp.newFolder("u")) { _, _ -> } }.exceptionOrNull() as UpdateException
        assertEquals(UpdateException.Kind.SizeMismatch, e.kind)
    }

    @Test fun releaseWithoutSha256IsNotInstalled() = runTest {
        val i = ReleaseInfo("android-v0.2.0", "0.2.0", "gnotes-0.2.0.apk", host() + "/dl/a.apk", 5, null, "")
        val e = runCatching { source.download(i, tmp.newFolder("u")) { _, _ -> } }.exceptionOrNull() as UpdateException
        assertEquals(UpdateException.Kind.NoChecksum, e.kind)
    }

    @Test fun assetOnAnotherHostIsRefused() = runTest {
        val i = ReleaseInfo("android-v0.2.0", "0.2.0", "gnotes-0.2.0.apk", "http://evil.example:1/a.apk", 5, "http://evil.example:1/a.sha256", "")
        val e = runCatching { source.download(i, tmp.newFolder("u")) { _, _ -> } }.exceptionOrNull() as UpdateException
        assertEquals(UpdateException.Kind.UntrustedHost, e.kind); assertEquals(0, server.requestCount)
    }
}

private class FakePrefs : UpdatePrefs {
    var last = 0L; var token: String? = null
    override suspend fun token() = token
    override suspend fun setToken(token: String?) { this.token = token?.takeIf { it.isNotBlank() } }
    override suspend fun lastCheckMillis() = last
    override suspend fun setLastCheck(millis: Long) { last = millis }
}

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateManagerTest {
    private val info = ReleaseInfo("android-v0.2.0", "0.2.0", "gnotes-0.2.0.apk", "u", 5, "s", "n")
    private var latest: ReleaseInfo? = info
    private var failure: Throwable? = null
    private val auth = UpdateException(UpdateException.Kind.Auth, "HTTP 403")
    private val source = object : UpdateSource {
        override suspend fun latest(): ReleaseInfo? { failure?.let { throw it }; return latest }
        override suspend fun download(info: ReleaseInfo, dir: File, progress: (Long, Long) -> Unit) = File(dir, info.apkName).also { it.parentFile!!.mkdirs(); it.writeText("x") }
    }
    private var canInstall = true
    private val installed = mutableListOf<String>()
    private val installer = object : ApkInstaller {
        override fun canInstall() = canInstall
        override fun openInstallPermissionSettings() {}
        override fun install(apk: File, expectedVersion: String) { installed += expectedVersion }
    }
    private val prefs = FakePrefs()
    @get:Rule val tmp = TemporaryFolder()

    private fun manager(current: String = "0.1.0", enabled: Boolean = true) =
        UpdateManager(source, prefs, installer, current, tmp.root, CoroutineScope(UnconfinedTestDispatcher()), enabled)

    @Test fun newerReleaseIsOffered() { val m = manager(); m.checkNow(); assertEquals(UpdateState.Available(info), m.state.value) }

    @Test fun sameVersionIsUpToDate() { val m = manager("0.2.0"); m.checkNow(); assertTrue(m.state.value is UpdateState.UpToDate) }

    @Test fun noReleasesYetIsUpToDateNotAnError() { latest = null; val m = manager(); m.checkNow(); assertTrue(m.state.value is UpdateState.UpToDate) }

    @Test fun userCheckSaysWhyItFailedButBackgroundCheckStaysQuiet() {
        failure = UpdateException(UpdateException.Kind.Network, "Can't reach the release server")
        val m = manager(); m.checkIfDue(); assertEquals(UpdateState.Idle, m.state.value)
        m.checkNow(); assertEquals("Can't reach the release server", (m.state.value as UpdateState.Failed).message)
    }

    @Test fun refusedAnonymousCheckAsksForATokenAndRetriesWithIt() {
        failure = auth
        val m = manager(); m.checkIfDue(); assertEquals(UpdateState.Idle, m.state.value)
        m.checkNow(); assertEquals(UpdateState.NeedsToken(rejected = false), m.state.value)
        failure = null; m.setToken("abc")
        assertEquals("abc", prefs.token); assertTrue(m.state.value is UpdateState.Available)
    }

    @Test fun aRefusedTokenSaysSo() {
        failure = auth; prefs.token = "bad"
        val m = manager(); m.checkNow(); assertEquals(UpdateState.NeedsToken(rejected = true), m.state.value)
    }

    @Test fun debugBuildsNeverCheck() { val m = manager(enabled = false); m.checkNow(); assertEquals(UpdateState.Disabled, m.state.value) }

    @Test fun automaticCheckWaitsForTheInterval() {
        prefs.last = System.currentTimeMillis(); val m = manager(); m.checkIfDue(); assertEquals(UpdateState.Idle, m.state.value)
    }

    @Test fun anOfferIsLookedForAgainAtTheNextStart() {
        manager().checkNow(); assertEquals(0L, prefs.last)
        val next = manager(); next.checkIfDue(); assertTrue(next.state.value is UpdateState.Available)
        latest = null; next.checkNow(); assertTrue(prefs.last > 0)
    }

    @Test fun anAutomaticCheckLeavesAnOfferAlone() {
        val m = manager(); m.checkNow(); m.install(); m.onInstallStatus(false, "Install canceled")
        prefs.last = 0; m.checkIfDue()
        assertEquals(UpdateState.Failed("Install canceled", info), m.state.value)
    }

    @Test fun theOfferStandsFromFoundToInstalled() {
        assertNull(UpdateState.Idle.offered); assertNull(UpdateState.Failed("x").offered)
        listOf(UpdateState.Available(info), UpdateState.Downloading(info, 0, 1), UpdateState.NeedsInstallPermission(info), UpdateState.Installing(info), UpdateState.AwaitingConfirmation(info), UpdateState.Failed("x", info))
            .forEach { assertEquals(info, it.offered) }
    }

    @Test fun comingBackWithInstallsAllowedGoesOnByItself() {
        canInstall = false; val m = manager(); m.checkNow(); m.install(); m.onAppBackground()
        m.onAppForeground(); assertTrue(m.state.value is UpdateState.NeedsInstallPermission)
        canInstall = true; m.onAppForeground(); assertEquals(listOf("0.2.0"), installed)
    }

    @Test fun anInstallWithNoReasonGivenSaysItDidNotFinish() {
        val m = manager(); m.checkNow(); m.install(); m.onInstallStatus(false, null)
        assertEquals(UpdateState.Failed("The install did not finish", info), m.state.value)
    }

    @Test fun installDownloadsThenHandsOver() { val m = manager(); m.checkNow(); m.install(); assertEquals(listOf("0.2.0"), installed); assertTrue(m.state.value is UpdateState.Installing) }

    @Test fun installNeedsPermissionFirst() { canInstall = false; val m = manager(); m.checkNow(); m.install(); assertTrue(m.state.value is UpdateState.NeedsInstallPermission); assertTrue(installed.isEmpty()) }
}
