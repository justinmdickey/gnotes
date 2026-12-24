package com.erisdor.gnotes.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** What [UpdateManager] needs from the release server. Faked in tests. */
interface UpdateSource {
    /** The newest Android release, or null when none has been published yet. */
    suspend fun latest(): ReleaseInfo?
    suspend fun download(info: ReleaseInfo, dir: File, progress: (done: Long, total: Long) -> Unit): File
}

/**
 * Forgejo releases for one repository. The repository is public, but a Forgejo with REQUIRE_SIGNIN_VIEW still refuses anonymous
 * reads (HTTP 403), so [token] (a read-only token the user pastes, if ever needed) is sent as `Authorization: token ...`.
 * Nothing is sent when there is none. Asset URLs must point at the same host as [baseUrl]; a release body cannot steer
 * the download, or the token, somewhere else.
 */
class ForgejoUpdateSource(
    client: OkHttpClient,
    /** The user's Forgejo token; null sends no credentials. */
    private val token: suspend () -> String?,
    private val baseUrl: String = DEFAULT_BASE,
    private val repo: String = DEFAULT_REPO,
    /** Always true in the app; tests talk to a local MockWebServer. */
    private val requireHttps: Boolean = true,
) : UpdateSource {
    private val base: HttpUrl = baseUrl.toHttpUrl().also { require(!requireHttps || it.isHttps) { "updates need https" } }
    /** Redirects are followed, but never from https down to http. */
    internal val http: OkHttpClient = if (requireHttps) client.newBuilder().followSslRedirects(false).build() else client

    override suspend fun latest(): ReleaseInfo? = withContext(Dispatchers.IO) {
        val url = base.newBuilder().addPathSegments("api/v1/repos/$repo/releases")
            .addQueryParameter("draft", "false").addQueryParameter("pre-release", "false").addQueryParameter("limit", "30").build()
        ReleaseParser.parseList(call(url, token()) { it.body.string() })
    }

    override suspend fun download(info: ReleaseInfo, dir: File, progress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        val auth = token()
        val shaUrl = info.sha256Url ?: throw UpdateException(UpdateException.Kind.NoChecksum, NO_CHECKSUM)
        val expected = Checksum.parse(call(trusted(shaUrl), auth) { it.body.string() }, info.apkName)
            ?: throw UpdateException(UpdateException.Kind.NoChecksum, NO_CHECKSUM)
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() } // an older download is never reused
        val out = File(dir, info.apkName)
        val tmp = File(dir, info.apkName + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            call(trusted(info.apkUrl), auth) { resp ->
                val len = resp.body.contentLength().takeIf { it > 0 } ?: info.apkSize
                resp.body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n); digest.update(buf, 0, n); total += n
                            progress(total, len)
                        }
                    }
                }
            }
            if (info.apkSize > 0 && total != info.apkSize) {
                throw UpdateException(UpdateException.Kind.SizeMismatch, DAMAGED)
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected) throw UpdateException(UpdateException.Kind.ChecksumMismatch, DAMAGED)
            if (!tmp.renameTo(out)) throw IOException("could not move the download into place")
            out
        } catch (t: Throwable) {
            tmp.delete(); out.delete()
            throw t
        }
    }

    private fun trusted(url: String): HttpUrl {
        val u = url.toHttpUrl()
        if (u.host != base.host || u.port != base.port || (requireHttps && !u.isHttps)) {
            throw UpdateException(UpdateException.Kind.UntrustedHost, "The release points at another server, so it was refused")
        }
        return u
    }

    private fun <T> call(url: HttpUrl, auth: String?, read: (okhttp3.Response) -> T): T {
        val req = Request.Builder().url(url).header("Accept", "application/json, */*").get()
            .apply { if (!auth.isNullOrBlank()) header("Authorization", "token $auth") }
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                when {
                    resp.code == 401 || resp.code == 403 -> throw UpdateException(UpdateException.Kind.Auth, "The update server answered ${resp.code}")
                    resp.code == 429 -> throw UpdateException(UpdateException.Kind.Network, "Too many checks. Try again later")
                    !resp.isSuccessful -> throw UpdateException(UpdateException.Kind.Network, "The update server answered ${resp.code}")
                }
                return read(resp)
            }
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException(UpdateException.Kind.Network, UpdateException.UNREACHABLE)
        }
    }

    companion object {
        const val DEFAULT_BASE = "https://git.erisdor.com"
        const val DEFAULT_REPO = "justin/gnotes"
        private const val NO_CHECKSUM = "The release has no checksum, so it was not installed"
        private const val DAMAGED = "The download was damaged, so it was deleted"
    }
}
