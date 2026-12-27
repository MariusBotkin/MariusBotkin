package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.AppOnlyProtos
import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.google.protobuf.ByteString
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64

/** Channel keys and names, read the way the firmware reads them. */
object ChannelKeys {
    const val SLOTS = 8

    /** Meshtastic limits a channel name to 11 bytes. */
    const val MAX_NAME_BYTES = 11

    /** The key every Meshtastic radio ships with; it protects nothing. */
    private val DEFAULT_KEY = byteArrayOf(
        0xd4.toByte(), 0xf1.toByte(), 0xbb.toByte(), 0x3a, 0x20, 0x29, 0x07, 0x59,
        0xf0.toByte(), 0xbc.toByte(), 0xff.toByte(), 0xab.toByte(), 0xcf.toByte(), 0x4e, 0x69, 0x01)

    enum class Protection(val label: String) {
        NONE("sans chiffrement, tout le monde peut lire"),
        PUBLIC("clé publique, tout le monde peut lire"),
        PRIVATE("clé privée")
    }

    fun protection(channel: Channel, all: List<Channel>): Protection {
        val key = channel.settings.psk
        if (key.isEmpty) {
            // The firmware lends the primary key to a secondary channel that has none.
            val primary = all.firstOrNull { it.role == Channel.Role.PRIMARY }
            return if (channel.role == Channel.Role.SECONDARY && primary != null && primary.index != channel.index &&
                !primary.settings.psk.isEmpty) protection(primary, all) else Protection.NONE
        }
        if (key.size() == 1) return if (key.byteAt(0).toInt() == 0) Protection.NONE else Protection.PUBLIC
        // The one-byte forms expand to the default key with a shifted last byte.
        val bytes = key.toByteArray()
        val isDefault = bytes.size == 16 && (0 until 15).all { bytes[it] == DEFAULT_KEY[it] }
        return if (isDefault) Protection.PUBLIC else Protection.PRIVATE
    }

    fun displayName(channel: Channel): String = channel.settings.name.ifBlank {
        if (channel.role == Channel.Role.PRIMARY) "Principal" else "Canal ${channel.index}"
    }

    fun random(): ByteString = ByteString.copyFrom(ByteArray(32).also { SecureRandom().nextBytes(it) })

    /** Same rule as the official plugin, so its users can share a password with this one. */
    fun fromPassword(password: String): ByteString =
        ByteString.copyFrom(MessageDigest.getInstance("SHA-256").digest(password.toByteArray(Charsets.UTF_8)))

    /** Why this password must not be used, or null. */
    fun passwordProblem(password: String): String? =
        if (password.length < 12) "12 caractères au moins : un mot de passe court se devine." else null

    fun format(key: ByteString): String = Base64.encode(key.toByteArray())

    /** A key typed or pasted as base64; null when it is not a key a radio accepts. */
    fun parse(text: String): ByteString? {
        val clean = text.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ByteString.EMPTY
        val bytes = decodeBase64(clean) ?: return null
        return if (bytes.size in intArrayOf(1, 16, 32)) ByteString.copyFrom(bytes) else null
    }

    /** Accepts both base64 alphabets, with or without padding. */
    internal fun decodeBase64(text: String): ByteArray? = try {
        Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
            .decode(text.replace('+', '-').replace('/', '_'))
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** The https://meshtastic.org/e/#... links that carry channels and radio settings. */
object ChannelLink {
    private const val BASE = "https://meshtastic.org/e/#"

    /** Eight channels take some 700 characters. */
    private const val MAX_LINK = 4096

    class Import(val settings: List<ChannelSettings>, val lora: LoRaConfig?, val addOnly: Boolean)

    fun encode(channels: List<Channel>, lora: LoRaConfig): String {
        val set = AppOnlyProtos.ChannelSet.newBuilder().setLoraConfig(lora)
        channels.filter { it.role == Channel.Role.PRIMARY }.forEach { set.addSettings(it.settings) }
        channels.filter { it.role == Channel.Role.SECONDARY }.sortedBy { it.index }.forEach { set.addSettings(it.settings) }
        return BASE + Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(set.build().toByteArray())
    }

    fun decode(link: String): Import? {
        val clean = link.trim()
        if (clean.length > MAX_LINK) return null
        val hash = clean.indexOf('#')
        if (hash < 0 || !clean.substring(0, hash).contains("meshtastic.org/e/", ignoreCase = true)) return null
        // Some versions put the option after the data: "#CgM...?add=true".
        val data = clean.substring(hash + 1).substringBefore('?').filterNot { it.isWhitespace() }
        val addOnly = clean.contains("add=true", ignoreCase = true)
        val bytes = ChannelKeys.decodeBase64(data) ?: return null
        val set = try {
            AppOnlyProtos.ChannelSet.parseFrom(bytes)
        } catch (_: com.google.protobuf.InvalidProtocolBufferException) {
            return null
        }
        if (set.settingsCount == 0 || set.settingsCount > ChannelKeys.SLOTS) return null
        return Import(set.settingsList, if (set.hasLoraConfig()) set.loraConfig else null, addOnly)
    }
}
