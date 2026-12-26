package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.graphics.drawable.Drawable
import com.atakmap.android.data.URIContentManager
import com.atakmap.android.data.URIContentSender
import com.atakmap.android.data.URIHelper
import com.atakmap.android.maps.MapView
import com.atakmap.android.missionpackage.file.MissionPackageConfiguration
import com.atakmap.android.missionpackage.file.MissionPackageManifest
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.plugin.R
import java.io.File

/** Adds « Meshtastic » to the choices of ATAK's own Send window, for photos and small files. */
class AtakSender(private val plugin: Context, private val map: MapView, bridge: AtakMeshtasticBridge) : URIContentSender {
    private val ui = PaneViews(plugin, map.context)
    private val share = FileShare(ui, map.context, bridge)

    fun start() = URIContentManager.getInstance().registerSender(this)
    fun stop() = URIContentManager.getInstance().unregisterSender(this)

    override fun getName(): String = "Meshtastic"
    override fun getIcon(): Drawable? = plugin.getDrawable(R.drawable.ic_meshtastic)
    override fun isSupported(contentURI: String?): Boolean = filesOf(contentURI).isNotEmpty()

    override fun sendContent(contentURI: String?, callback: URIContentSender.Callback?): Boolean {
        val files = filesOf(contentURI)
        if (files.isEmpty()) return false
        forgetTemporaryMarker(contentURI)
        val send = { file: File -> share.offer(file) { callback?.onSentContent(this, contentURI, true) } }
        if (files.size == 1) send(files[0])
        else ui.menu("Un fichier à la fois : lequel ?", files.map { it.name to { send(it) } })
        return true
    }

    /**
     * ATAK hands over one file, or a data package. One that was made just for sending lists its
     * files (a photo comes with its marker); one that was saved before is a file itself.
     */
    private fun filesOf(uri: String?): List<File> {
        val manifest = manifestOf(uri)
        val files = if (manifest == null) listOfNotNull(URIHelper.getFile(uri))
            else manifest.localFiles.ifEmpty { listOfNotNull(manifest.path?.let { File(it) }) }
        return files.filter { it.isFile && !it.name.endsWith(".aux.xml") }
    }

    private fun manifestOf(uri: String?): MissionPackageManifest? =
        if (uri?.startsWith("mpm://") == true) URIHelper.getManifest(uri) else null

    /** For a photo without a marker ATAK makes an invisible one and expects it gone after sending. */
    private fun forgetTemporaryMarker(uri: String?) {
        manifestOf(uri)?.mapItems.orEmpty()
            .filter { it.getParameter(MissionPackageConfiguration.PARAMETER_DeleteWithPackage)?.value == "true" }
            .mapNotNull { it.getParameter(MissionPackageConfiguration.PARAMETER_UID)?.value }
            .forEach { map.rootGroup.deepFindUID(it)?.removeFromGroup() }
    }
}
