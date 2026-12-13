package com.erisdor.gnotes.update

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Hands a verified APK to the system package installer. The Android implementation is [PackageInstallerApkInstaller]. */
interface ApkInstaller {
    /** True when this app may install packages (the "install unknown apps" switch for it). */
    fun canInstall(): Boolean
    /** Opens the system page where the user allows it. */
    fun openInstallPermissionSettings()
    /** Starts the install. Throws [UpdateException] (kind Install) when the file is not an update of this app. */
    fun install(apk: File, expectedVersion: String)
    /** Abandons every install session this app has open (stale ones after a restart, or the one the user cancelled). */
    fun abandonSessions() {}
    /** Removes the "update ready" notification, if one is showing. */
    fun clearConfirmNotification() {}
}

/**
 * The update flow: check at most every [checkIntervalMillis] (and on demand), download, verify the sha256, hand over to the
 * installer. Every step is a state in [state]. Never installs by itself: the user taps Install, then Android asks once more.
 */
class UpdateManager(
    private val source: UpdateSource,
    private val prefs: UpdatePrefs,
    private val installer: ApkInstaller,
    private val currentVersion: String,
    private val cacheDir: File,
    private val scope: CoroutineScope,
    private val enabled: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis,
    private val checkIntervalMillis: Long = 6 * 3_600_000L,
    private val installTimeoutMillis: Long = 2 * 60_000L,
) {
    private val _state = MutableStateFlow<UpdateState>(if (enabled) UpdateState.Idle else UpdateState.Disabled)
    val state: StateFlow<UpdateState> = _state
    private var job: Job? = null
    private var verified: Pair<ReleaseInfo, File>? = null
    private var timeoutJob: Job? = null
    private var sessionsCleaned = false
    /** True while an activity of the app is started. Set from MainActivity. */
    private var foreground = false
    /** Opens Android's confirm screen. Held while [UpdateState.AwaitingConfirmation]. */
    private var pendingConfirm: (() -> Unit)? = null
    /** The confirm screen still has to open by itself the next time the app is in front. */
    private var autoLaunch = false

    /** The automatic check when the app opens: only when the last one is over the interval old, and not for a release the user put off. */
    fun checkIfDue() { if (enabled) check(force = false) }

    fun checkNow() { if (enabled) check(force = true) }

    private fun check(force: Boolean) {
        val busy = _state.value
        if (busy is UpdateState.Checking || busy is UpdateState.Downloading || busy is UpdateState.Installing || busy is UpdateState.AwaitingConfirmation) return
        // first look after a process start: an install session left by a dead process can never report back
        if (!sessionsCleaned) { sessionsCleaned = true; runCatching { installer.abandonSessions() } }
        job = scope.launch {
            val now = clock()
            if (!force && now - prefs.lastCheckMillis() < checkIntervalMillis) return@launch
            val before = _state.value
            _state.value = UpdateState.Checking
            val hadToken = !prefs.token().isNullOrBlank()
            try {
                val info = source.latest()
                prefs.setLastCheck(now)
                _state.value = when {
                    info == null -> UpdateState.UpToDate(now)
                    !Versions.isNewer(info.version, currentVersion) -> UpdateState.UpToDate(now)
                    !force && prefs.skippedTag() == info.tag -> UpdateState.UpToDate(now)
                    else -> UpdateState.Available(info)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateException) {
                Log.w(TAG, "check failed: ${e.kind}")
                if (e.kind == UpdateException.Kind.Auth) {
                    // asks for a token only when the user opened the dialog; a background check stays quiet
                    _state.value = if (force) UpdateState.NeedsToken(rejected = hadToken) else UpdateState.Idle
                    return@launch
                }
                // a failed background check stays quiet; a check the user asked for says why
                _state.value = if (force) UpdateState.Failed(e.message.orEmpty()) else before.takeIf { it !is UpdateState.Checking } ?: UpdateState.Idle
            } catch (t: Throwable) {
                Log.w(TAG, "check failed: ${t.javaClass.simpleName}")
                _state.value = if (force) UpdateState.Failed("Update check failed: ${t.javaClass.simpleName}") else UpdateState.Idle
            }
        }
    }

    /** "Later": hides the banner and stops the automatic check from offering this release again. */
    fun dismiss() {
        val s = _state.value
        val info = (s as? UpdateState.Available)?.info ?: (s as? UpdateState.NeedsInstallPermission)?.info ?: (s as? UpdateState.Failed)?.info
        scope.launch {
            if (info != null) prefs.setSkippedTag(info.tag)
            _state.value = UpdateState.Idle
        }
    }

    /** Download, verify, then install. Also the retry after the user allowed installs from this app. */
    fun install() {
        val info = when (val s = _state.value) {
            is UpdateState.Available -> s.info
            is UpdateState.NeedsInstallPermission -> s.info
            is UpdateState.Failed -> s.info ?: return
            else -> return
        }
        sessionsCleaned = true
        job = scope.launch {
            try {
                val ready = verified?.takeIf { it.first.tag == info.tag && it.second.isFile }?.second ?: run {
                    _state.value = UpdateState.Downloading(info, 0, info.apkSize)
                    source.download(info, File(cacheDir, "updates")) { d, t ->
                        _state.value = UpdateState.Downloading(info, d, t)
                    }.also { verified = info to it }
                }
                if (!installer.canInstall()) { _state.value = UpdateState.NeedsInstallPermission(info); return@launch }
                _state.value = UpdateState.Installing(info)
                startTimeout(info)
                installer.install(ready, info.version)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateException) {
                Log.w(TAG, "install failed: ${e.kind}")
                timeoutJob?.cancel()
                verified = null
                _state.value = UpdateState.Failed(e.message.orEmpty(), info)
            } catch (t: Throwable) {
                Log.w(TAG, "install failed: ${t.javaClass.simpleName}: ${t.message}")
                timeoutJob?.cancel()
                verified = null
                _state.value = UpdateState.Failed("Update failed: ${t.message ?: t.javaClass.simpleName}", info)
            }
        }
    }

    /** Saves (or with blank, removes) the Forgejo token, then checks straight away. */
    fun setToken(token: String?) {
        scope.launch {
            prefs.setToken(token)
            _state.value = UpdateState.Idle
            check(force = true)
        }
    }

    /** Whether an update token is saved (the Update token row shows Set or Not set). */
    suspend fun hasToken(): Boolean = !prefs.token().isNullOrBlank()

    fun openInstallPermissionSettings() = installer.openInstallPermissionSettings()

    /** What tapping the banner or the Settings row does in the current state. */
    fun onTap() {
        when (val s = _state.value) {
            is UpdateState.Available -> install()
            is UpdateState.NeedsInstallPermission -> if (installer.canInstall()) install() else installer.openInstallPermissionSettings()
            is UpdateState.Failed -> if (s.info != null) install() else checkNow()
            is UpdateState.AwaitingConfirmation -> launchConfirm()
            else -> checkNow()
        }
    }

    /** No status from Android within [installTimeoutMillis] of handing over the APK: give up so Retry works. */
    private fun startTimeout(info: ReleaseInfo) {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(installTimeoutMillis)
            if ((_state.value as? UpdateState.Installing)?.info == info) {
                Log.w(TAG, "no installer status after ${installTimeoutMillis / 1000}s")
                runCatching { installer.abandonSessions() }
                _state.value = UpdateState.Failed("Android did not respond to the install. Try again", info)
            }
        }
    }

    /**
     * Android wants the user's confirmation. [launch] opens its screen, [notify] posts the "tap to install" notification.
     * With the app in front the screen opens now; otherwise (Android drops activity launches from the background)
     * the intent is held, a notification is posted, and it opens when the app next comes to the front.
     */
    fun onConfirmationNeeded(launch: () -> Unit, notify: () -> Unit) {
        val info = when (val s = _state.value) {
            is UpdateState.Installing -> s.info
            is UpdateState.AwaitingConfirmation -> s.info
            else -> { Log.w(TAG, "confirmation for no running install, ignored"); return }
        }
        timeoutJob?.cancel()
        pendingConfirm = launch
        _state.value = UpdateState.AwaitingConfirmation(info)
        if (foreground) {
            autoLaunch = false
            launchConfirm()
        } else {
            autoLaunch = true
            runCatching(notify)
        }
    }

    /** Opens the held confirm screen ("Install now"). */
    fun launchConfirm() {
        val launch = pendingConfirm ?: return
        installer.clearConfirmNotification()
        runCatching(launch).onFailure {
            Log.w(TAG, "confirm launch failed: ${it.javaClass.simpleName}")
            val info = (_state.value as? UpdateState.AwaitingConfirmation)?.info
            clearPending()
            _state.value = UpdateState.Failed("Could not open the installer: ${it.javaClass.simpleName}", info)
        }
    }

    fun onAppForeground() {
        foreground = true
        if (autoLaunch && _state.value is UpdateState.AwaitingConfirmation) { autoLaunch = false; launchConfirm() }
    }

    fun onAppBackground() { foreground = false }

    /** "Cancel": abandons the install session and goes back to the release being offered. */
    fun cancelInstall() {
        val s = _state.value
        val info = (s as? UpdateState.Installing)?.info ?: (s as? UpdateState.AwaitingConfirmation)?.info ?: return
        timeoutJob?.cancel()
        clearPending()
        runCatching { installer.abandonSessions() }
        _state.value = UpdateState.Available(info)
    }

    private fun clearPending() {
        pendingConfirm = null; autoLaunch = false
        installer.clearConfirmNotification()
    }

    /** The installer reported back (from the status receiver). Success normally kills the process before this matters. */
    fun onInstallStatus(success: Boolean, message: String?) {
        val s = _state.value
        val info = (s as? UpdateState.Installing)?.info ?: (s as? UpdateState.AwaitingConfirmation)?.info
        Log.i(TAG, "installer status success=$success ${message.orEmpty()}")
        // a late status for a session that was cancelled or timed out is not news
        if (info == null) return
        timeoutJob?.cancel()
        clearPending()
        if (!success) _state.value = UpdateState.Failed(message ?: "The installer did not finish", info)
    }

    private companion object { const val TAG = "AppUpdate" }
}
