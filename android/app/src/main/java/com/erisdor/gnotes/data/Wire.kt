package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.ApiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** The one place a request is sent and an error turned into plain English; shared by [GnotesApi] and [AppApi]. */
internal object Wire {
    suspend fun send(c: OkHttpClient, json: Json, req: Request, signingIn: Boolean = false): String = withContext(Dispatchers.IO) {
        try {
            c.newCall(req).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) {
                    val msg = runCatching { json.decodeFromString(ApiError.serializer(), text).message }.getOrNull()?.takeIf { it.isNotBlank() }
                    throw Errors.forStatus(r.code, msg, signingIn)
                }
                text
            }
        } catch (e: GnotesException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw GnotesException("That doesn't look like a server address.", cause = e)
        } catch (e: IOException) {
            throw Errors.network(e)
        }
    }

    fun <T> decode(json: Json, serializer: KSerializer<T>, text: String): T = try {
        json.decodeFromString(serializer, text)
    } catch (e: SerializationException) {
        throw GnotesException("That server didn't answer like Gnotes. Check the address.", cause = e)
    }
}
