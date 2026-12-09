package com.erisdor.gnotes.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Turns what the user typed into a base URL without a trailing slash, or null when it can't be a server address. */
object ServerUrl {
    fun normalize(input: String): String? {
        var s = input.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        if (!s.contains("://")) s = "https://$s"
        val url = s.toHttpUrlOrNull() ?: return null
        if (url.host.isEmpty()) return null
        // Keep a path prefix (a server behind a reverse proxy at /notes), drop query and fragment.
        val path = url.encodedPath.trimEnd('/')
        val port = if (url.port == HttpUrlDefault.of(url.scheme)) "" else ":${url.port}"
        val host = if (url.host.contains(':')) "[${url.host}]" else url.host
        return "${url.scheme}://$host$port$path"
    }
}

private object HttpUrlDefault {
    fun of(scheme: String) = if (scheme == "https") 443 else 80
}
