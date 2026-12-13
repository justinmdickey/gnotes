package com.erisdor.gnotes.ui.settings

import com.erisdor.gnotes.data.GnotesException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.net.UnknownServiceException
import javax.net.ssl.SSLException

/**
 * Connect: run [check] with what is typed and call [save] only when it passed. A failed check saves nothing and returns the
 * one-sentence error from [describe]; a pass saves and returns null.
 */
suspend fun connectThenSave(check: suspend () -> Result<Unit>, save: suspend () -> Unit, describe: (Throwable) -> String = ServerErrors::describe): String? {
    val result = try { check() } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
    val failure = result.exceptionOrNull() ?: run { save(); return null }
    return describe(failure)
}

/** The shared error lines of the Server screen: one sentence, says what to do, no codes (settings standard, section 6). */
object ServerErrors {
    const val PRODUCT = "gnotes"

    fun describe(e: Throwable, refused: Refused = Refused.Login): String {
        val cause = generateSequence(e) { it.cause }.take(6).toList()
        return when {
            cause.any { it is SSLException } -> "Secure connection failed."
            cause.any { it is UnknownServiceException } -> "Use https, or a local address."
            e is GnotesException && (e.status == 401 || e.status == 403) -> refused.line
            e is GnotesException && e.status == 429 -> "Too many attempts. Wait a minute."
            e is GnotesException && (e.status == 404 || e.status in 300..399) -> "That address isn't a $PRODUCT server."
            e is GnotesException && e.status >= 500 -> "The server had a problem. Try again."
            e is SerializationException || cause.any { it is SerializationException } -> "That address isn't a $PRODUCT server."
            e is IllegalArgumentException -> e.message ?: "Check the address."
            e is GnotesException && e.cause == null && e.status != 0 -> e.message.orEmpty()
            e is GnotesException || cause.any { it is IOException } -> "Can't reach the server. Check the address."
            else -> "Something went wrong. Try again."
        }
    }

    enum class Refused(val line: String) {
        Login("Wrong username or password."),
        Session("That account was refused."),
        Key("That key was refused."),
    }
}
