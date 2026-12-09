package com.erisdor.gnotes.data

/** A failure with a message fit to show the user. [unauthorized] means the stored key no longer works. */
class GnotesException(message: String, val unauthorized: Boolean = false, val status: Int = 0, cause: Throwable? = null) :
    Exception(message, cause)

object Errors {
    /** The one place that turns a transport error or a status into plain English. */
    fun forStatus(status: Int, serverMessage: String?, signingIn: Boolean = false): GnotesException = when {
        status == 401 && signingIn -> GnotesException("Wrong username or password.", status = status)
        status == 401 -> GnotesException("You were signed out. Sign in again.", unauthorized = true, status = status)
        status == 429 -> GnotesException("Too many attempts. Wait a minute and try again.", status = status)
        status == 403 -> GnotesException(serverMessage ?: "You can only view this.", status = status)
        status == 404 -> GnotesException(serverMessage ?: "That is gone or not shared with you.", status = status)
        status >= 500 -> GnotesException("The server had a problem (error $status).", status = status)
        else -> GnotesException(serverMessage ?: "The server said no (error $status).", status = status)
    }

    fun network(e: Throwable): GnotesException = GnotesException(
        when (e) {
            is java.net.UnknownHostException -> "Can't find that server. Check the address."
            is java.net.ConnectException -> "Can't connect to the server. Is it running, and is the address right?"
            is java.net.SocketTimeoutException -> "The server took too long to answer."
            is javax.net.ssl.SSLException -> "Couldn't make a secure connection. Check https or the certificate."
            else -> "Couldn't reach the server."
        },
        cause = e,
    )
}
