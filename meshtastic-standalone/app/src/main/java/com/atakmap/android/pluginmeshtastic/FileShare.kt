package com.atakmap.android.pluginmeshtastic

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import com.atakmap.android.ipc.AtakBroadcast
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatMessage
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshChat
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshFiles
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioPace
import com.atakmap.android.pluginmeshtastic.meshtastic.SharedFile
import com.atakmap.android.util.FileProviderHelper
import com.atakmap.coremap.filesystem.FileSystemUtils
import com.geeksville.mesh.ChannelProtos.Channel
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Taking or choosing a photo or a file, and asking before it goes out by radio. */
class FileShare(private val ui: PaneViews, private val atak: Context, private val bridge: AtakMeshtasticBridge) {
    private val handler = Handler(Looper.getMainLooper())
    private val files: MeshFiles? get() = bridge.files

    // ---- Choosing -------------------------------------------------------------------

    fun takePhoto(conversation: String) {
        if (refused(conversation, photo = true)) return
        val picture = File(FileSystemUtils.getItem("tmp").apply { mkdirs() }, "meshtastic-photo.jpg")
        picture.delete()
        val camera = {
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, FileProviderHelper.fromFile(atak, picture))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        launch(camera, "Impossible d'ouvrir l'appareil photo. Prends la photo avant, puis choisis « Choisir une photo ».") {
            if (picture.length() == 0L) say("L'appareil photo n'a rendu aucune image.")
            else preparePhoto(conversation, { picture.inputStream() }) { picture.delete() }
        }
    }

    fun pickPhoto(conversation: String) {
        if (refused(conversation, photo = true)) return
        launch({ chooser("image/*") }, NO_CHOOSER) { uri ->
            if (uri != null) preparePhoto(conversation, { atak.contentResolver.openInputStream(uri) })
        }
    }

    fun pickFile(conversation: String) {
        if (refused(conversation, photo = false)) return
        launch({ chooser("*/*") }, NO_CHOOSER) { uri ->
            if (uri == null) return@launch
            val source = Photos.Source { atak.contentResolver.openInputStream(uri) }
            background({ (atak.contentResolver.getType(uri)?.startsWith("image/") == true) to nameOf(uri) }) { kind ->
                if (kind?.first == true) preparePhoto(conversation, source)
                else prepareFile(conversation, kind?.second ?: "fichier", source)
            }
        }
    }

    /** Send a file ATAK already has: ask to whom, then the same way as the others. */
    fun offer(file: File, onSent: () -> Unit) {
        if (!bridge.isRadioReady()) {
            say("La radio Meshtastic n'est pas connectée.")
            return
        }
        pickConversation { conversation ->
            val source = Photos.Source { file.inputStream() }
            background({ Photos.read(source, 64) != null }) { picture ->
                if (refused(conversation, picture == true)) return@background
                if (picture == true) preparePhoto(conversation, source, onSent) else prepareFile(conversation, file.name, source, onSent)
            }
        }
    }

    private fun pickConversation(onPick: (String) -> Unit) {
        val chat = bridge.chat ?: return
        val channels = bridge.getChannels().filter { it.role != Channel.Role.DISABLED }
            .map { Choice("Canal ${chat.channelName(it.index)}", "tout le monde") { onPick(MeshChat.channelConversation(it.index)) } }
        val people = bridge.people().filter { it.info.user?.isUnmessagable != true }
            .map { Choice(it.name, it.ago()) { onPick(ChatText.nodeId(it.id)) } }
        ui.menuOf("Envoyer par Meshtastic à…", channels + people)
    }

    // ---- Checking and confirming ----------------------------------------------------

    private fun refused(conversation: String, photo: Boolean): Boolean {
        val files = files ?: return true
        val problem = files.refusal(conversation) ?: if (photo && files.photoLimit == 0)
            "Ce mode radio est trop lent pour une photo. Dans Réglages, choisis « Short Fast » ou « Medium Fast », " +
                "sur toutes les radios du groupe." else null
        if (problem != null) ui.inform("Envoi impossible", problem)
        return problem != null
    }

    private fun preparePhoto(conversation: String, source: Photos.Source, onDone: () -> Unit = {}) {
        val limit = files?.photoLimit ?: return
        Toast.makeText(atak, "Préparation de la photo…", Toast.LENGTH_SHORT).show()
        background({ Photos.shrink(source, limit) }) { small ->
            onDone()
            if (small == null) {
                say("Cette image n'a pas pu être lue.")
                return@background
            }
            val name = "photo-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".webp"
            confirm(conversation, SharedFile(name, true, small))
        }
    }

    private fun prepareFile(conversation: String, name: String, source: Photos.Source, onDone: () -> Unit = {}) {
        background({ source.open()?.use { readAtMost(it, SharedFile.MAX_UNPACKED) } }) { bytes ->
            onDone()
            if (bytes == null) say("Ce fichier n'a pas pu être lu, ou il est beaucoup trop gros pour la radio.")
            else confirm(conversation, SharedFile(name, false, bytes))
        }
    }

    private fun confirm(conversation: String, file: SharedFile) {
        val files = files ?: return
        background({ file.pack().size }) { size ->
            val problem = if (size == null) "Ce fichier n'a pas pu être préparé." else files.problem(conversation, file)
            if (size == null || problem != null) {
                ui.inform("Envoi impossible", problem ?: "")
                return@background
            }
            val pieces = RadioPace.pieces(size)
            val text = (if (file.photo) "" else SharedFile.cleanName(file.name) + "\n") +
                "${MeshFiles.kilobytes(size)}, soit $pieces morceau${if (pieces > 1) "x" else ""} et " +
                "${MeshFiles.duration(files.secondsFor(conversation, size))}. Seuls ceux qui ont ce plugin " +
                (if (file.photo) "la verront." else "le recevront.")
            val picture = if (file.photo) Photos.read({ file.bytes.inputStream() }, 800) else null
            ui.confirmPicture("Envoyer ${nameOf(conversation)} ?", picture, text,
                if (file.photo) "Envoyer la photo" else "Envoyer le fichier") {
                val refusal = files.send(conversation, file)
                if (refusal != null) ui.inform("Envoi impossible", refusal)
                else Toast.makeText(atak, "Envoi commencé. Tu peux le suivre dans Meshtastic, onglet Chat.", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** "sur le canal TAK" or "à Bravo". */
    private fun nameOf(conversation: String): String {
        val chat = bridge.chat ?: return "à $conversation"
        val channel = MeshChat.channelOf(conversation)
            ?: return "à " + (ChatText.nodeFromId(conversation)?.let { chat.nameOfSender(it) } ?: conversation)
        return "sur le canal ${chat.channelName(channel)}"
    }

    // ---- What was received ----------------------------------------------------------

    fun show(message: ChatMessage) {
        val picture = Photos.read({ File(message.file).inputStream() }, 1600)
        if (picture == null) say("Cette photo n'est plus sur ce téléphone.")
        else ui.showPicture(if (message.mine) "Ma photo" else "Photo de ${message.author}", picture, "Partager") { share(message) }
    }

    /** Let another application have it, for instance to save it in the gallery. */
    fun share(message: ChatMessage) = opening("Aucune application ne peut recevoir ce fichier.") {
        val send = Intent(Intent.ACTION_SEND).setType(if (message.photo) "image/webp" else "application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, FileProviderHelper.fromFile(atak, File(message.file)))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        atak.startActivity(Intent.createChooser(send, message.text))
    }

    /** ATAK's own import, which knows KML, GPX, data packages and the rest. */
    fun importInAtak(message: ChatMessage) = ui.confirm("Ouvrir dans ATAK ?",
        "ATAK va importer « ${message.text} »" + (if (message.mine) "." else ", envoyé par ${message.author}."), "Ouvrir") {
        AtakBroadcast.getInstance().sendBroadcast(Intent(IMPORT_FILE).putExtra("filepath", message.file))
    }

    // ---- Plumbing -------------------------------------------------------------------

    private fun chooser(type: String) = Intent(Intent.ACTION_GET_CONTENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE)

    /** Open another application. ATAK receives its answer and passes it on. */
    private fun launch(intent: () -> Intent, onFailure: String, onResult: (Uri?) -> Unit) {
        val answer = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, result: Intent?) {
                if (result?.getIntExtra("requestCode", 0) != REQUEST) return
                AtakBroadcast.getInstance().unregisterReceiver(this)
                if (result.getIntExtra("resultCode", 0) != Activity.RESULT_OK) return
                @Suppress("DEPRECATION")
                onResult(result.getParcelableExtra<Intent>("data")?.data)
            }
        }
        waiting?.let { AtakBroadcast.getInstance().unregisterReceiver(it) }
        waiting = answer
        AtakBroadcast.getInstance().registerReceiver(answer, AtakBroadcast.DocumentedIntentFilter(ACTIVITY_FINISHED,
            "The camera or the file chooser is done"))
        opening(onFailure) { (atak as Activity).startActivityForResult(intent(), REQUEST) }
    }

    private var waiting: BroadcastReceiver? = null

    private fun opening(onFailure: String, action: () -> Unit) {
        try {
            action()
        } catch (e: RuntimeException) {
            // No such application, or ATAK may not use the camera.
            Log.w(TAG, "Could not open another application", e)
            say(onFailure)
        }
    }

    private fun nameOf(uri: Uri): String {
        val name = try {
            atak.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: RuntimeException) {
            // Some file managers do not answer this question.
            null
        }
        return name ?: uri.lastPathSegment ?: "fichier"
    }

    private fun readAtMost(input: InputStream, most: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > most) return null
        }
    }

    /** Work away from the screen's thread, then come back to it; with null when it failed. */
    private fun <T : Any> background(work: () -> T?, then: (T?) -> Unit) {
        Thread({
            val result = try {
                work()
            } catch (e: Exception) {
                // Whatever another application's file does, it must not take ATAK down.
                Log.w(TAG, "Could not read a file", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Not enough memory to read a file", e)
                null
            }
            handler.post { then(result) }
        }, "meshtastic-share").start()
    }

    private fun say(text: String) = Toast.makeText(atak, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val TAG = "FileShare"
        const val REQUEST = 46_581
        const val ACTIVITY_FINISHED = "com.atakmap.android.ACTIVITY_FINISHED"
        const val IMPORT_FILE = "com.atakmap.android.importfiles.USER_HANDLE_IMPORT_FILE_ACTION"
        const val NO_CHOOSER = "Ce téléphone n'a pas d'application pour choisir un fichier."
    }
}
