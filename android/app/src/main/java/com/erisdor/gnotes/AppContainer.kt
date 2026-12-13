package com.erisdor.gnotes

import android.content.Context
import com.erisdor.gnotes.data.*
import com.erisdor.gnotes.model.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.erisdor.gnotes.update.*
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Lazy singletons, built once by [App]. No DI framework. */
class AppContainer(private val context: Context, private val cipher: SecretCipher = KeystoreCipher()) {
    /** Outlives screens: note saves started on the way out must finish. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
    /** Debug builds have another application id, so a release APK could not update them: the updater stays off there. */
    val updates: UpdateManager by lazy {
        val prefs = DataStoreUpdatePrefs(context.applicationContext, cipher)
        UpdateManager(
            // the saved token must reach the release calls, or a sign-in-only Forgejo refuses every check (0.2.0 bug)
            source = ForgejoUpdateSource(http, token = prefs::token), prefs = prefs,
            installer = PackageInstallerApkInstaller(context.applicationContext),
            currentVersion = BuildConfig.VERSION_NAME, cacheDir = context.applicationContext.cacheDir,
            scope = appScope, enabled = !BuildConfig.DEBUG,
        )
    }
    val api by lazy { GnotesApi(http) }
    val appApi by lazy { AppApi(http) }
    val ui by lazy { com.erisdor.gnotes.ui.UiPrefs(context) }
    /** What a shortcut, the widget or the share sheet asked for; the signed-in screen takes it and clears it. */
    val launch = MutableStateFlow<LaunchAction?>(null)
    val sessionStore = SessionStore(context.applicationContext, cipher)

    private val _session = MutableStateFlow<SessionState>(SessionState.Loading)
    val session: StateFlow<SessionState> = _session

    /** Lets the lists refresh when the app comes back to the front, but not more than every 30 seconds. */
    val foregroundRefresh = com.erisdor.gnotes.data.RefreshGate()
    /** Notes being made: the editor opens on a local id at once and calls the function to make the real one in the background. */
    val drafts = java.util.concurrent.ConcurrentHashMap<String, suspend () -> com.erisdor.gnotes.model.Note>()
    /** Notes opened to be written in (Today's): the editor puts the caret in the body, with the keyboard up, the first time it shows one of these. */
    val bodyFocus: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** The words a note was found by: the note opened from a search result scrolls to the first of them and shows it. */
    val findHint = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Editors that were closed with typing still to save: reopening the same note waits for them, so it never reads the text from before. */
    val settling = java.util.concurrent.ConcurrentHashMap<String, NoteEditor>()
    /** Network, server reachability and unsynced typing, for the line under the header. */
    val sync = SyncMonitor()
    val network by lazy { NetworkWatcher(context, sync) }
    /** Tree and opened notes kept on the phone for offline use; tied to the signed-in user, wiped on sign-out. */
    val offline by lazy { OfflineCache(java.io.File(context.applicationContext.filesDir, "offline")) }
    val tree by lazy { TreeRepository(api, appApi, ::currentSession, ::signedOut, onReach = sync::server, cache = offline) }
    val types by lazy { TypesRepository({ tree.read { a, s -> a.types(s) } }, { tree.read { a, s -> a.starterTypes(s) } },
        { t, n, k, m -> tree.change { a, s -> a.addProperty(s, t, n, k, m) } }) }
    val views by lazy {
        ViewsRepository(object : ViewsRemote {
            override suspend fun list() = tree.read { a, s -> a.views(s) }
            override suspend fun create(name: String, query: com.erisdor.gnotes.model.ViewQuery, layout: kotlinx.serialization.json.JsonObject) = tree.read { a, s -> a.createView(s, name, query, layout) }
            override suspend fun update(id: String, name: String?, query: com.erisdor.gnotes.model.ViewQuery?, layout: kotlinx.serialization.json.JsonObject?) = tree.read { a, s -> a.updateView(s, id, name, query, layout) }
            override suspend fun delete(id: String) = tree.read { a, s -> a.deleteView(s, id) }
            override suspend fun run(query: com.erisdor.gnotes.model.ViewQuery, limit: Int, offset: Int) = tree.read { a, s -> a.runQuery(s, query, limit, offset) }
        })
    }
    val reminders by lazy { com.erisdor.gnotes.reminders.ReminderScheduler(context.applicationContext) }
    val tasks by lazy {
        TasksRepository(tree).also { it.onLoaded = { list -> reminders.sync(com.erisdor.gnotes.reminders.ReminderPlanner.plan(list, System.currentTimeMillis())) } }
    }

    private val _features = MutableStateFlow(com.erisdor.gnotes.model.Features())
    /** What the server can do (Scribe, summaries, photo reading, voice transcription); all off until the first answer arrives. */
    val features: StateFlow<com.erisdor.gnotes.model.Features> = _features

    suspend fun loadFeatures() {
        try { _features.value = tree.read { a, s -> a.features(s) } } catch (_: GnotesException) { /* keep what we had */ }
    }

    /** The Scribe conversation lives as long as the app, so switching tabs doesn't lose it. */
    val askChat by lazy {
        AskChat(appScope, { msgs, onS, onT, onA -> tree.read { a, s -> a.ask(s, msgs, onS, onT, onA) } }, { act -> tree.read { a, s -> a.undoAskAction(s, act) } })
    }

    private fun currentSession(): Session? = (_session.value as? SessionState.SignedIn)?.session

    suspend fun restore() {
        val s = sessionStore.load()
        if (s != null) offline.bind(who(s)) else offline.clear()
        _session.value = if (s != null) SessionState.SignedIn(s) else SessionState.SignedOut
        if (s != null) com.erisdor.gnotes.reminders.ReminderWorker.enqueue(context.applicationContext)
    }

    suspend fun signIn(url: String, username: String, password: String) {
        val s = api.signIn(url, username, password, "Gnotes Android")
        sessionStore.save(s)
        offline.bind(who(s))
        _session.value = SessionState.SignedIn(s)
        com.erisdor.gnotes.reminders.ReminderWorker.enqueue(context.applicationContext)
    }

    suspend fun join(base: String, token: String, username: String, displayName: String, password: String) {
        val s = api.join(base, token, username, displayName, password, "Gnotes Android")
        sessionStore.save(s)
        offline.bind(who(s))
        _session.value = SessionState.SignedIn(s)
        com.erisdor.gnotes.reminders.ReminderWorker.enqueue(context.applicationContext)
    }

    /**
     * Points the signed-in account at another address of the same server (the LAN name instead of the tailnet one). Asks the new
     * address who this key belongs to first and changes nothing unless it is the same account: a wrong address never signs anyone out.
     */
    suspend fun changeAddress(newBase: String): String? {
        val s = currentSession() ?: return "Not signed in."
        if (newBase == s.baseUrl) {
            return com.erisdor.gnotes.ui.settings.connectThenSave({ runCatching { appApi.me(s); Unit } }, {})
        }
        return com.erisdor.gnotes.ui.settings.connectThenSave(
            check = { runCatching { val me = appApi.me(s.copy(baseUrl = newBase)); if (me.username.isNotEmpty() && me.username != s.username) throw IllegalArgumentException("That address is a different account.") } },
            save = {
                val moved = s.copy(baseUrl = newBase)
                sessionStore.save(moved)
                offline.bind(who(moved))
                _session.value = SessionState.SignedIn(moved)
            },
        )
    }

    suspend fun signOut() {
        // Take this device's key off the server too, so sign-ins don't pile up keys there. Best effort: offline still signs out.
        val s = currentSession()
        val id = s?.keyId
        if (s != null && id != null) kotlinx.coroutines.withTimeoutOrNull(4000) { runCatching { appApi.revokeApiKey(s, id) } }
        sessionStore.clear()
        signedOut()
    }

    private fun who(s: Session) = "${s.baseUrl}|${s.username}"

    private fun signedOut() {
        offline.clear()
        reminders.cancelAll()
        com.erisdor.gnotes.reminders.ReminderWorker.cancel(context.applicationContext)
        tree.reset()
        types.reset()
        views.reset()
        tasks.reset()
        askChat.clear()
        _features.value = com.erisdor.gnotes.model.Features()
        _session.value = SessionState.SignedOut
    }
}

sealed interface SessionState {
    data object Loading : SessionState
    data object SignedOut : SessionState
    data class SignedIn(val session: Session) : SessionState
}
