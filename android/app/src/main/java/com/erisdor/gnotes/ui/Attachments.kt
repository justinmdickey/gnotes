package com.erisdor.gnotes.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.erisdor.gnotes.AppContainer
import com.erisdor.gnotes.data.AttachLogic
import com.erisdor.gnotes.data.GnotesException
import com.erisdor.gnotes.model.AttachmentMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** What the note screen does with attachments: upload, read a photo, transcribe a memo, remove. Text edits go through [setText]. */
class AttachController(
    private val container: AppContainer,
    private val noteId: String,
    private val scope: CoroutineScope,
    private val context: Context,
    private val text: () -> String,
    private val cursor: () -> Int,
    private val setText: (String, Int) -> Unit,
    private val toast: (String) -> Unit,
    private val maxUpload: () -> Long,
) {
    var busy by mutableStateOf(setOf<String>()); private set
    var uploading by mutableStateOf(false); private set
    var metas by mutableStateOf(mapOf<String, AttachmentMeta>()); private set
    var auth by mutableStateOf<Pair<String, String>?>(null); private set   // base url, cookie header

    private fun fail(e: Exception, what: String) = toast(if (e is GnotesException) e.message.orEmpty() else what)

    suspend fun loadAuth() {
        auth = runCatching { container.tree.read { api, s -> s.baseUrl to api.cookieHeader(s) } }.getOrNull()
    }

    suspend fun loadMeta(id: String) {
        if (metas.containsKey(id)) return
        runCatching { container.tree.read { api, s -> api.attachmentMeta(s, id) } }.onSuccess { metas = metas + (id to it) }
    }

    fun url(id: String) = auth?.let { "${it.first}/api/attachments/$id" }

    fun addPhoto(uri: Uri) = upload(uri, photo = true)
    fun addFile(uri: Uri) = upload(uri, photo = false)

    private fun upload(uri: Uri, photo: Boolean) {
        scope.launch { send(withContext(Dispatchers.IO) { read(uri, photo) }, photo) }
    }

    /**
     * A picture or GIF the keyboard or the clipboard handed over. The right to read its address ends when the call that brought it returns, so
     * the bytes are taken here and now; the upload and the block in the note then follow like any photo (see [AttachLogic.receivedName]).
     */
    fun addReceived(uri: Uri) {
        val raw = try { readRaw(uri) } catch (e: Exception) { toast("Couldn't add that picture"); return }
        scope.launch { send(withContext(Dispatchers.IO) { shrink(raw, true) }, true) }
    }

    private suspend fun send(file: Triple<String, String, ByteArray>, photo: Boolean) {
        uploading = true
        try {
            val (name, mime, data) = file
            val limit = maxUpload().takeIf { it > 0 } ?: (50L shl 20)
            if (data.size > limit) { toast("$name is over the ${AttachLogic.humanSize(limit)} limit"); return }
            val meta = container.tree.read { api, s -> api.upload(s, noteId, name, mime, data) }
            metas = metas + (meta.id to meta)
            embed(meta.id, if (photo) "Photo" else meta.filename.ifBlank { name }, file = !photo)
        } catch (e: GnotesException) { toast(e.message.orEmpty()) } catch (e: Exception) { toast("Couldn't add that file") }
        finally { uploading = false }
    }

    /** A recorded voice memo: uploaded, put in the note, then transcribed onto the line under it when the server can. */
    fun addRecording(file: File, transcribeToo: Boolean) {
        scope.launch {
            uploading = true
            try {
                val data = withContext(Dispatchers.IO) { file.readBytes().also { file.delete() } }
                val meta = container.tree.read { api, s -> api.upload(s, noteId, "Voice memo.m4a", "audio/mp4", data) }
                metas = metas + (meta.id to meta)
                embed(meta.id, "Voice memo", file = false)
                if (transcribeToo) transcribe(meta.id)
            } catch (e: GnotesException) { toast(e.message.orEmpty()) } catch (e: Exception) { toast("Couldn't save the recording") }
            finally { uploading = false }
        }
    }

    private fun embed(id: String, label: String, file: Boolean) {
        val (t, c) = AttachLogic.insert(text(), cursor(), AttachLogic.embedLine(label, id, file))
        setText(t, c)
    }

    fun readPhoto(id: String) = run(id, "No text found in this photo", "Couldn't read the photo") { api, s -> api.photoText(s, id) }
    fun transcribe(id: String) = run(id, "No speech found in this recording", "Couldn't transcribe the recording") { api, s -> api.transcribe(s, id) }

    private fun run(id: String, none: String, failed: String, call: suspend (com.erisdor.gnotes.data.AppApi, com.erisdor.gnotes.model.Session) -> String) {
        if (id in busy) return
        busy = busy + id
        scope.launch {
            try {
                val words = container.tree.read(call)
                if (words.isBlank()) toast(none)
                else AttachLogic.writeUnder(text(), id, words)?.let { setText(it, cursor().coerceAtMost(it.length)) }
            } catch (e: Exception) { fail(e, failed) } finally { busy = busy - id }
        }
    }

    /** Downloads a file into the cache and hands it to whatever app opens that type. */
    fun open(id: String) {
        if (id in busy) return
        busy = busy + id
        scope.launch {
            try {
                val meta = metas[id] ?: container.tree.read { api, s -> api.attachmentMeta(s, id) }
                val data = container.tree.read { api, s -> api.downloadAttachment(s, id) }
                val f = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "share").apply { mkdirs() }
                    File(dir, meta.filename.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "file" }).also { it.writeBytes(data) }
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
                val view = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, meta.mime.ifBlank { "*/*" })
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(view) } catch (_: android.content.ActivityNotFoundException) { toast("No app here can open that file") }
            } catch (e: Exception) { fail(e, "Couldn't open the file") } finally { busy = busy - id }
        }
    }

    fun remove(id: String) {
        val before = text()
        val after = AttachLogic.remove(before, id)
        if (after != before) setText(after, cursor().coerceAtMost(after.length))
    }

    private fun read(uri: Uri, photo: Boolean) = shrink(readRaw(uri), photo)

    private fun readRaw(uri: Uri): Triple<String, String, ByteArray> {
        val cr = context.contentResolver
        var name: String? = null
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) name = it.getString(0) }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: error("unreadable")
        return Triple(name?.takeIf { it.isNotBlank() } ?: AttachLogic.receivedName(mime), mime, bytes)
    }

    private fun shrink(f: Triple<String, String, ByteArray>, photo: Boolean): Triple<String, String, ByteArray> {
        val (name, mime, bytes) = f
        if (photo && mime.startsWith("image/") && mime != "image/gif" && mime != "image/svg+xml") {
            squash(bytes)?.let { if (it.size < bytes.size) return Triple(name.substringBeforeLast('.') + ".jpg", "image/jpeg", it) }
        }
        return f
    }

    /** Photos are scaled to 2560 px and saved as JPEG, like the web app, when that is smaller. */
    private fun squash(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2560) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it); bmp.recycle() }.toByteArray()
    }
}

/** The photos, memos and files of the note, as a row of tiles above the keyboard bar. Tap one for what you can do with it. */
@Composable
fun AttachmentStrip(noteText: String, ctl: AttachController, onOpen: (AttachLogic.Embed, AttachLogic.Kind) -> Unit) {
    val embeds = remember(noteText) { AttachLogic.find(noteText).distinctBy { it.id } }
    if (embeds.isEmpty() && !ctl.uploading) return
    LaunchedEffect(embeds.map { it.id }) { if (ctl.auth == null) ctl.loadAuth(); embeds.forEach { ctl.loadMeta(it.id) } }
    Surface(color = Gnotes.colors.headerbarBg) {
        Column {
            HorizontalDivider(color = Gnotes.colors.border)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ctl.uploading) Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
                for (e in embeds) {
                    val meta = ctl.metas[e.id]
                    val kind = AttachLogic.kindOf(e, meta?.mime)
                    Tile(e, kind, meta, ctl, onClick = { onOpen(e, kind) })
                }
            }
        }
    }
}

@Composable
private fun Tile(e: AttachLogic.Embed, kind: AttachLogic.Kind, meta: AttachmentMeta?, ctl: AttachController, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val modifier = Modifier.size(64.dp).clip(shape).clickable(onClick = onClick)
    val working = e.id in ctl.busy
    Box(modifier.then(Modifier), contentAlignment = Alignment.Center) {
        val url = ctl.url(e.id)
        val cookie = ctl.auth?.second
        if (kind == AttachLogic.Kind.Photo && url != null && cookie != null) {
            val req = ImageRequest.Builder(LocalContext.current).data(url).httpHeaders(NetworkHeaders.Builder().set("Cookie", cookie).build()).build()
            AsyncImage(req, e.label.ifBlank { "Photo" }, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    when (kind) {
                        AttachLogic.Kind.Memo -> Icon(Icons.Filled.PlayArrow, null, tint = Gnotes.colors.accent)
                        AttachLogic.Kind.File -> Text(meta?.filename?.substringAfterLast('.', "")?.uppercase().orEmpty().ifBlank { "FILE" }, style = MaterialTheme.typography.labelMedium, color = Gnotes.colors.accent)
                        else -> Text("Photo", style = MaterialTheme.typography.labelSmall, color = Gnotes.colors.dimFg)
                    }
                    Text(e.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Gnotes.colors.dimFg)
                }
            }
        }
        if (working) Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)) { Box(contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) } }
    }
}

/** What to do with one attachment. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentSheet(e: AttachLogic.Embed, kind: AttachLogic.Kind, ctl: AttachController, canEdit: Boolean, photoText: Boolean, transcription: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { runCatching { player?.release() } } }
    fun toggle() {
        if (playing) { runCatching { player?.stop(); player?.release() }; player = null; playing = false; return }
        val url = ctl.url(e.id) ?: return
        val cookie = ctl.auth?.second ?: return
        val mp = MediaPlayer()
        runCatching {
            mp.setDataSource(context, Uri.parse(url), mapOf("Cookie" to cookie))
            mp.setOnCompletionListener { playing = false; runCatching { it.release() }; player = null }
            mp.setOnPreparedListener { it.start() }
            mp.prepareAsync(); player = mp; playing = true
        }.onFailure { runCatching { mp.release() } }
    }
    GSheet(onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(e.label.ifBlank { kind.name }, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            if (kind == AttachLogic.Kind.Memo) SheetRow(if (playing) "Stop" else "Play") { toggle() }
            if (kind == AttachLogic.Kind.File) SheetRow("Open") { ctl.open(e.id); onDismiss() }
            if (kind == AttachLogic.Kind.Photo && photoText && canEdit) SheetRow("Get text from photo") { ctl.readPhoto(e.id); onDismiss() }
            if (kind == AttachLogic.Kind.Memo && transcription && canEdit) SheetRow("Transcribe") { ctl.transcribe(e.id); onDismiss() }
            if (canEdit) SheetRow("Remove from note") { ctl.remove(e.id); onDismiss() }
        }
    }
}

@Composable
private fun SheetRow(label: String, onClick: () -> Unit) {
    Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyLarge)
}

/** Records a voice memo with the microphone; Stop hands the file back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecorderSheet(onDone: (File) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var seconds by remember { mutableStateOf(0) }
    var denied by remember { mutableStateOf(false) }

    fun start() {
        val f = File.createTempFile("memo", ".m4a", context.cacheDir)
        @Suppress("DEPRECATION") val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100); r.setAudioEncodingBitRate(64000); r.setAudioChannels(1)
            r.setOutputFile(f.absolutePath)
            r.prepare(); r.start()
            recorder = r; file = f
        }.onFailure { runCatching { r.release() }; f.delete(); denied = true }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) start() else denied = true }
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start() else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
    LaunchedEffect(recorder) { while (recorder != null) { delay(1000); seconds++ } }
    fun finish(keep: Boolean) {
        val r = recorder; val f = file
        recorder = null
        runCatching { r?.stop() }.onFailure { /* too short to keep */ }
        runCatching { r?.release() }
        if (keep && f != null && f.length() > 0) onDone(f) else f?.delete()
        if (!keep || f == null) onDismiss()
    }
    DisposableEffect(Unit) { onDispose { if (recorder != null) { runCatching { recorder?.stop() }; runCatching { recorder?.release() }; file?.delete() } } }

    GSheet({ finish(false) }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Voice memo", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            if (denied) {
                Text("Gnotes can't use the microphone. Allow it in the app's settings to record.", color = MaterialTheme.colorScheme.error)
                GTextButton(onClick = onDismiss, tone = Tone.Quiet) { Text("Close") }
            } else {
                Text("%d:%02d".format(seconds / 60, seconds % 60), style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GTextButton(onClick = { finish(false) }, tone = Tone.Quiet) { Text("Cancel") }
                    Button(onClick = { finish(true) }, enabled = recorder != null) { Text("Stop and add") }
                }
            }
        }
    }
}

/** An attachment or picture line drawn in the reading view: the photo itself, or a chip for a memo or a file. Tap for what you can do with it. */
@Composable
fun EmbedBlock(b: com.erisdor.gnotes.data.MdBlock.Embed, ctl: AttachController, onOpen: (AttachLogic.Embed, AttachLogic.Kind) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val id = b.target.removePrefix("att:").takeIf { b.target.startsWith("att:") }
    if (id == null) {
        // A picture from the web.
        if (b.target.startsWith("http://") || b.target.startsWith("https://"))
            AsyncImage(b.target, b.label.ifBlank { "Picture" }, Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(shape), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
        else Text(b.label.ifBlank { b.target }, color = Gnotes.colors.dimFg)
        return
    }
    val e = AttachLogic.Embed(id, b.label, !b.image, 0)
    val meta = ctl.metas[id]
    val kind = AttachLogic.kindOf(e, meta?.mime)
    val url = ctl.url(id)
    val cookie = ctl.auth?.second
    if (kind == AttachLogic.Kind.Photo) {
        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 420.dp).clip(shape).background(Gnotes.colors.entryBg).clickable { onOpen(e, kind) }, Alignment.Center) {
            if (url != null && cookie != null) {
                val req = ImageRequest.Builder(LocalContext.current).data(url).httpHeaders(NetworkHeaders.Builder().set("Cookie", cookie).build()).build()
                AsyncImage(req, b.label.ifBlank { "Photo" }, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
            }
            if (id in ctl.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    } else {
        Row(
            Modifier.fillMaxWidth().clip(shape).background(Gnotes.colors.entryBg).clickable { onOpen(e, kind) }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (kind == AttachLogic.Kind.Memo) Icon(Icons.Filled.PlayArrow, null, tint = Gnotes.colors.accent) else GIconView("file", tint = Gnotes.colors.accent)
            Column(Modifier.weight(1f)) {
                Text(b.label.ifBlank { meta?.filename ?: "Attachment" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = if (kind == AttachLogic.Kind.Memo) "Voice memo" else meta?.let { AttachLogic.humanSize(it.size) }
                if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = Gnotes.colors.dimFg)
            }
            if (id in ctl.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}
