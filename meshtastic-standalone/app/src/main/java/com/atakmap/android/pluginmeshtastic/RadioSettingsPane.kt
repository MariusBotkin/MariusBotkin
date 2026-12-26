package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChannelKeys
import com.atakmap.android.pluginmeshtastic.meshtastic.ChannelLink
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshChat
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioSettings
import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.google.protobuf.ByteString

/**
 * Radio settings in the Settings tab. Everything the user changes stays in [draft] until
 * "Appliquer"; until then the radio is untouched.
 */
class RadioSettingsPane(private val container: LinearLayout, dialogContext: Context,
                        private val bridge: AtakMeshtasticBridge, private val callsign: () -> String) {
    private val ui = PaneViews(container.context, dialogContext)
    private val handler = Handler(Looper.getMainLooper())

    private var radio: RadioSettings? = null
    private var draft: RadioSettings? = null
    private var busy = false
    private var message = ""
    private var ready = false

    /** The radio sent its settings, or the link came up or went down. */
    fun onRadioChanged() {
        val read = bridge.readRadioSettings()
        if (read == radio && bridge.isRadioReady() == ready) return
        if (read != null) {
            val edited = draft?.let { d -> radio?.let { d.changesFrom(it).isNotEmpty() } } ?: false
            val sameRadio = radio?.owner?.id == read.owner.id
            if (!edited || !sameRadio) draft = read
            radio = read
        }
        rebuild()
    }

    fun rebuild() {
        ready = bridge.isRadioReady()
        container.removeAllViews()
        val old = radio
        val new = draft
        if (busy || !ready || old == null || new == null) {
            val card = ui.card(container, "Réglages de la radio")
            ui.text(card, when {
                message.isNotEmpty() && (busy || !ready) -> message
                bridge.isLockdownGated() -> "La radio est verrouillée. Déverrouille-la en bas de cette page."
                ready -> "Lecture des réglages de la radio…"
                else -> "Connecte une radio dans l'onglet Connexion pour voir et changer ses réglages."
            }, 14f, PaneViews.WHITE)
            if (ready && !busy) ui.button(card, "Lire la radio") { read() }
        } else {
            radioCard(old, new)
            channelCard(old, new)
            applyCard(old, new)
        }
        chatCard()
    }

    private fun edit(change: (RadioSettings) -> RadioSettings) {
        draft = draft?.let(change)
        message = ""
        rebuild()
    }

    private fun read() {
        message = ""
        draft = radio
        bridge.refreshRadioSettings()
        rebuild()
    }

    // ---- Radio ----------------------------------------------------------------------

    private fun radioCard(old: RadioSettings, new: RadioSettings) {
        val recent = bridge.hasRecentFirmware()
        val card = ui.card(container, "Radio")
        ui.button(card, "Profil équipe : régler pour ATAK") { confirmProfile() }
        ui.row(card, "Région", RadioOptions.regionLabel(new.lora.region), old.lora.region != new.lora.region) {
            val choices = RadioOptions.regions(recent)
            ui.choose("Région", choices.map { it.label }, choices.indexOfFirst { it.value == new.lora.region }) { i ->
                edit { it.withRegion(choices[i].value, recent) }
            }
        }
        val mode = if (new.lora.usePreset) RadioOptions.presetLabel(new.lora.modemPreset).substringBefore(" :") else "Personnalisé"
        ui.row(card, "Mode radio", mode,
            old.lora.modemPreset != new.lora.modemPreset || old.lora.usePreset != new.lora.usePreset) {
            val choices = RadioOptions.presets(new.lora.region, recent)
            ui.choose("Mode radio", choices.map { it.label },
                if (new.lora.usePreset) choices.indexOfFirst { it.value == new.lora.modemPreset } else -1) { i ->
                edit { it.withPreset(choices[i].value) }
            }
        }
        ui.row(card, "Portée du réseau", RadioOptions.hopsLabel(new.lora.hopLimit), old.lora.hopLimit != new.lora.hopLimit) {
            ui.choose("Combien de radios peuvent relayer un message ?", RadioOptions.hops.map { it.label },
                RadioOptions.hops.indexOfFirst { it.value == new.lora.hopLimit }) { i ->
                edit { it.withLora { hopLimit = RadioOptions.hops[i].value } }
            }
        }
        ui.row(card, "Puissance", RadioOptions.powerLabel(new.lora.txPower), old.lora.txPower != new.lora.txPower) {
            ui.choose("Puissance d'émission", RadioOptions.powers.map { it.label },
                RadioOptions.powers.indexOfFirst { it.value == new.lora.txPower }) { i ->
                edit { it.withLora { txPower = RadioOptions.powers[i].value } }
            }
        }
        ui.row(card, "Rôle", RadioOptions.roleLabel(new.device.role), old.device.role != new.device.role) {
            ui.choose("Rôle de la radio", RadioOptions.roles.map { it.label },
                RadioOptions.roles.indexOfFirst { it.value == new.device.role }) { i ->
                edit { it.withDevice { role = RadioOptions.roles[i].value } }
            }
        }
        ui.row(card, "Relaie les messages de", RadioOptions.rebroadcastLabel(new.device.rebroadcastMode),
            old.device.rebroadcastMode != new.device.rebroadcastMode) {
            ui.choose("Relayer les messages de", RadioOptions.rebroadcasts.map { it.label },
                RadioOptions.rebroadcasts.indexOfFirst { it.value == new.device.rebroadcastMode }) { i ->
                edit { it.withDevice { rebroadcastMode = RadioOptions.rebroadcasts[i].value } }
            }
        }
        ui.row(card, "Nom", new.owner.longName, old.owner.longName != new.owner.longName) {
            askName("Nom de la radio", "Le nom que voient les autres.", new.owner.longName, RadioSettings.MAX_LONG_NAME) {
                    name -> edit { it.withOwner { longName = name } }
            }
        }
        ui.row(card, "Nom court", new.owner.shortName, old.owner.shortName != new.owner.shortName) {
            askName("Nom court", "4 lettres ou chiffres au plus, affichés sur l'écran des radios.", new.owner.shortName,
                RadioSettings.MAX_SHORT_NAME) { name -> edit { it.withOwner { shortName = name } } }
        }
        RadioOptions.dutyCycle(new.lora.region)?.let {
            ui.text(card, "Dans cette région, la loi limite chaque radio à $it du temps en émission. La radio s'arrête d'elle-même à la limite.")
        }
        if (new.lora.overrideDutyCycle) {
            ui.text(card, "Attention : cette radio ignore la limite légale de temps d'émission.", 12f, PaneViews.ORANGE)
            ui.button(card, "Respecter la limite légale") { edit { it.withLora { overrideDutyCycle = false } } }
        }
        if (!new.lora.txEnabled) {
            ui.text(card, "L'émission est coupée : cette radio ne peut qu'écouter.", 12f, PaneViews.ORANGE)
            ui.button(card, "Activer l'émission") { edit { it.withLora { txEnabled = true } } }
        }
    }

    private fun askName(title: String, note: String, current: String, max: Int, onName: (String) -> Unit) =
        ui.ask(title, note, current) { typed ->
            val name = typed.trim()
            when {
                name.isEmpty() -> "Écris un nom."
                ChatText.bytes(name) > max -> "Trop long."
                else -> {
                    onName(name)
                    null
                }
            }
        }

    private fun confirmProfile() = ui.confirm("Profil équipe",
        "Prépare les réglages conseillés avec ATAK : Europe 868 MHz si la région n'est pas réglée, mode Short Fast, " +
            "3 relais, rôle TAK, et ton indicatif ATAK comme nom.\n\nRien n'est envoyé à la radio avant « Appliquer ».", "Préparer") {
        edit { it.withTeamProfile(callsign(), bridge.hasRecentFirmware()) }
    }

    // ---- Channels -------------------------------------------------------------------

    private fun channelCard(old: RadioSettings, new: RadioSettings) {
        val card = ui.card(container, "Canaux et clés")
        ui.text(card, "Pour s'entendre, toutes les radios du groupe doivent avoir le même nom de canal et la même clé.")
        for (channel in new.channels) {
            if (channel.role == Channel.Role.DISABLED) continue
            val protection = ChannelKeys.protection(channel, new.channels)
            val before = old.channels.first { it.index == channel.index }
            ui.row(card, (if (channel.role == Channel.Role.PRIMARY) "Principal : " else "Canal ${channel.index} : ") +
                ChannelKeys.displayName(channel),
                if (protection == ChannelKeys.Protection.PRIVATE) "clé privée" else "public",
                !RadioSettings.sameChannel(before, channel)) { channelMenu(channel, protection) }
        }
        val primary = new.primary
        if (primary != null && ChannelKeys.protection(primary, new.channels) != ChannelKeys.Protection.PRIVATE) {
            ui.text(card, "Le canal principal est public. Le plugin n'y envoie ni ta position ni ton chat ATAK : " +
                "touche-le pour lui mettre une clé.", 12f, PaneViews.ORANGE)
        }
        ui.button(card, "Ajouter un canal") { addChannel() }
        ui.button(card, "Partager mes canaux") { shareLink() }
        ui.button(card, "Importer un lien Meshtastic") { importLink() }
    }

    private fun channelMenu(channel: Channel, protection: ChannelKeys.Protection) {
        val items = mutableListOf<Pair<String, () -> Unit>>(
            "Clé à partir d'un mot de passe d'équipe" to { askPassword(channel) },
            "Nouvelle clé au hasard" to { setKey(channel, ChannelKeys.random()) },
            "Coller une clé" to { askKey(channel) },
            "Renommer" to { askChannelName(channel) }
        )
        if (protection == ChannelKeys.Protection.PRIVATE && !channel.settings.psk.isEmpty) {
            items.add("Copier la clé" to { ui.copy("Clé du canal", ChannelKeys.format(channel.settings.psk)) })
        }
        if (channel.role == Channel.Role.SECONDARY) {
            items.add("Supprimer ce canal" to { edit { it.withoutChannel(channel.index) } })
        }
        ui.menu("${ChannelKeys.displayName(channel)} (${protection.label})", items)
    }

    private fun change(channel: Channel, edit: ChannelSettings.Builder.() -> Unit) = edit {
        it.withChannel(channel.toBuilder().setSettings(channel.settings.toBuilder().apply(edit)).build())
    }

    private fun setKey(channel: Channel, key: ByteString) = change(channel) { psk = key }

    private fun askPassword(channel: Channel) = ui.ask("Mot de passe d'équipe",
        "Tape le même sur chaque appareil du groupe : la clé en est tirée. " +
            (if (channel.role == Channel.Role.PRIMARY) "Le canal prend le nom TAK, comme avec le plugin Meshtastic officiel. " else "") +
            "Prends un mot de passe long, au moins 12 caractères.", "") { typed ->
        val password = typed.trim()
        if (password.length < 8) "8 caractères au moins."
        else {
            change(channel) {
                psk = ChannelKeys.fromPassword(password)
                if (channel.role == Channel.Role.PRIMARY) name = "TAK"
            }
            null
        }
    }

    private fun askKey(channel: Channel) = ui.ask("Coller une clé",
        "La clé telle que l'affiche l'application Meshtastic (texte en base64).", "") { typed ->
        val key = ChannelKeys.parse(typed)
        if (key == null || key.size() < 16) "Ce n'est pas une clé Meshtastic valide."
        else {
            setKey(channel, key)
            null
        }
    }

    private fun askChannelName(channel: Channel) = ui.ask("Nom du canal",
        "11 lettres au plus. Le nom doit être identique sur toutes les radios du groupe.", channel.settings.name) { typed ->
        val name = typed.trim()
        if (ChatText.bytes(name) > ChannelKeys.MAX_NAME_BYTES) "Trop long."
        else {
            change(channel) { this.name = name }
            null
        }
    }

    private fun addChannel() {
        val slot = draft?.freeSlot
        if (slot == null) {
            ui.inform("Ajouter un canal", "Les 8 canaux de la radio sont déjà utilisés.")
            return
        }
        ui.ask("Nouveau canal", "Son nom, 11 lettres au plus. Il reçoit une clé au hasard : partage ensuite tes canaux avec le groupe.", "") { typed ->
            val name = typed.trim()
            when {
                name.isEmpty() -> "Écris un nom."
                ChatText.bytes(name) > ChannelKeys.MAX_NAME_BYTES -> "Trop long."
                else -> {
                    val settings = ChannelSettings.newBuilder().setName(name).setPsk(ChannelKeys.random())
                    edit { it.withChannel(Channel.newBuilder().setIndex(slot).setRole(Channel.Role.SECONDARY).setSettings(settings).build()) }
                    null
                }
            }
        }
    }

    private fun shareLink() {
        val current = draft ?: return
        val link = ChannelLink.encode(current.channels, current.lora)
        ui.menu("Ce lien contient tes clés : envoie-le seulement aux personnes du groupe", listOf(
            "Envoyer…" to { ui.share("Canaux Meshtastic", link) },
            "Copier le lien" to { ui.copy("Canaux Meshtastic", link) }
        ))
    }

    private fun importLink() = ui.ask("Importer un lien",
        "Colle un lien https://meshtastic.org/e/#… reçu d'un autre membre du groupe. Il remplace les canaux de cette radio, " +
            "sauf si le lien dit seulement d'en ajouter.", "", multiline = true) { typed ->
        val link = ChannelLink.decode(typed)
        val result = link?.let { draft?.withImport(it) }
        when {
            link == null -> "Ce lien n'est pas un lien de canaux Meshtastic."
            result == null -> "Il n'y a plus assez de place parmi les 8 canaux."
            else -> {
                edit { result }
                null
            }
        }
    }

    // ---- Applying -------------------------------------------------------------------

    private fun applyCard(old: RadioSettings, new: RadioSettings) {
        val changes = new.changesFrom(old)
        val card = ui.card(container, if (changes.isEmpty()) "Radio à jour" else "À appliquer")
        if (message.isNotEmpty()) ui.text(card, message, 14f, PaneViews.WHITE)
        if (changes.isEmpty()) {
            if (message.isEmpty()) ui.text(card, "Ces réglages sont ceux de la radio.")
        } else {
            ui.text(card, changes.joinToString("\n") { "• $it" }, 13f, PaneViews.ORANGE)
            ui.button(card, "Appliquer", PaneViews.BLUE) { confirmApply(old, new, changes) }
            ui.button(card, "Annuler mes changements") { edit { old } }
        }
        ui.button(card, "Lire la radio") { read() }
    }

    private fun confirmApply(old: RadioSettings, new: RadioSettings, changes: List<String>) {
        val shared = old.lora.region != new.lora.region || old.lora.modemPreset != new.lora.modemPreset ||
            old.lora.usePreset != new.lora.usePreset || old.channels != new.channels
        ui.confirm("Appliquer à la radio ?", changes.joinToString("\n") { "• $it" } +
            "\n\nLa radio redémarre, compte environ une minute." +
            (if (shared) "\n\nLes autres radios du groupe doivent avoir la même région, le même mode radio, le même nom " +
                "de canal et la même clé. Sinon elles ne t'entendent plus." else ""), "Appliquer") { apply(old, new) }
    }

    private fun apply(old: RadioSettings, new: RadioSettings) {
        busy = true
        message = "Écriture dans la radio…"
        rebuild()
        bridge.applyRadioSettings(old, new) { text, done ->
            handler.post {
                message = text
                if (done) {
                    busy = false
                    // Show what the radio really holds now, and keep what it did not take as a draft.
                    bridge.readRadioSettings()?.let {
                        radio = it
                        draft = new.settledIn(it)
                    }
                }
                rebuild()
            }
        }
    }

    // ---- Chat gateway ---------------------------------------------------------------

    private fun chatCard() {
        val options = bridge.chatOptions
        val card = ui.card(container, "Chat et passerelle ATAK")
        val modes = listOf(
            MeshChat.Mode.BOTH to "Tout le monde (ATAK et radios simples)",
            MeshChat.Mode.TEXT to "Tout le monde, en texte simple seulement",
            MeshChat.Mode.TAK to "Utilisateurs d'ATAK seulement"
        )
        val short = mapOf(MeshChat.Mode.BOTH to "tout le monde", MeshChat.Mode.TEXT to "tout le monde (texte simple)",
            MeshChat.Mode.TAK to "ATAK seulement")
        ui.row(card, "Le chat d'ATAK est envoyé à", short.getValue(options.mode())) {
            ui.choose("Envoyer le chat d'ATAK à", modes.map { it.second }, modes.indexOfFirst { it.first == options.mode() }) { i ->
                bridge.setChatOption(AtakMeshtasticBridge.PREF_CHAT_MODE, modes[i].first.name)
                rebuild()
            }
        }
        val channels = bridge.getChannels().filter { it.role != Channel.Role.DISABLED }
        val name = channels.firstOrNull { it.index == options.gatewayChannel() }?.let { ChannelKeys.displayName(it) }
            ?: "Canal ${options.gatewayChannel()}"
        ui.row(card, "Canal relié à ATAK", name) {
            if (channels.isEmpty()) ui.inform("Canal relié à ATAK", "Connecte d'abord une radio.")
            else ui.choose("Canal relié à « All Chat Rooms »", channels.map { ChannelKeys.displayName(it) },
                channels.indexOfFirst { it.index == options.gatewayChannel() }) { i ->
                bridge.setChatOption(AtakMeshtasticBridge.PREF_CHAT_CHANNEL, channels[i].index)
                rebuild()
            }
        }
        ui.switch(card, "Montrer les messages Meshtastic dans le chat d'ATAK",
            "Les messages des gens sans ATAK arrivent aussi dans « All Chat Rooms », et leurs messages privés dans tes contacts.",
            options.showInAtak()) { bridge.setChatOption(AtakMeshtasticBridge.PREF_CHAT_IN_ATAK, it) }
        ui.switch(card, "Autoriser l'envoi sur un canal public",
            "Déconseillé : n'importe qui à portée peut alors lire ta position et tes messages.",
            options.allowPublic()) { bridge.setChatOption(AtakMeshtasticBridge.PREF_ALLOW_PUBLIC, it) }
    }
}
