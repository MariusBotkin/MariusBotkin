package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ImageSpan
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatLine
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatMessage
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatStatus
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatStore
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshChat
import com.atakmap.android.pluginmeshtastic.meshtastic.TeamColors
import com.atakmap.android.pluginmeshtastic.plugin.R
import com.geeksville.mesh.ChannelProtos.Channel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The Chat tab: one conversation, written like the traffic log of a radio operator. */
class ChatPane(private val ui: PaneViews, atak: Context, private val bridge: AtakMeshtasticBridge,
               private val onUnread: (Int) -> Unit) : Page, ChatStore.Listener {
    private val share = FileShare(ui, atak, bridge)
    private val handler = Handler(Looper.getMainLooper())
    private val title = ui.label("", 15f, PaneViews.TEXT, true)
    private val side = ui.label("", 12.5f, PaneViews.DIM)
    private val list = ListView(ui.context)
    private val problem = ui.label("", 13f, PaneViews.BAD)
    private val input = EditText(ui.context)
    private val adapter = Messages()
    override val view: View = build()

    private var conversation = MeshChat.channelConversation(bridge.chatOptions.gatewayChannel())
    private var shown = false
    private var ticks = 0
    private val changed = Runnable { draw() }

    private fun build(): View {
        val page = ui.column()
        val head = ui.line()
        head.background = ui.touchable(ui.ruled(PaneViews.STRONG_RULE))
        head.setPadding(ui.dp(PaneViews.SIDE), 0, ui.dp(PaneViews.SIDE), 0)
        title.isSingleLine = true
        title.compoundDrawablePadding = ui.dp(5)
        title.setCompoundDrawables(null, null, ui.icon(R.drawable.ic_down), null)
        head.addView(title, ui.wrap())
        side.gravity = Gravity.END
        side.isSingleLine = true
        head.addView(side, ui.share(1f).apply { leftMargin = ui.dp(10) })
        head.contentDescription = "Changer de conversation"
        head.setOnClickListener { pickConversation() }
        page.addView(head, ui.across(ui.dp(38)))

        list.divider = null
        list.dividerHeight = 0
        list.isStackFromBottom = true
        list.transcriptMode = AbsListView.TRANSCRIPT_MODE_NORMAL
        list.selector = ui.touchable(null)
        list.isDrawSelectorOnTop = true
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> onMessageTapped(adapter.getItem(position).message) }
        page.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        problem.show(false)
        problem.setBackgroundColor(PaneViews.BAR)
        problem.setPadding(ui.dp(PaneViews.SIDE), ui.dp(8), ui.dp(PaneViews.SIDE), 0)
        page.addView(problem, ui.across())
        page.addView(inputBar(), ui.across())
        return page
    }

    private fun inputBar(): View {
        val bar = ui.line()
        bar.setBackgroundColor(PaneViews.BAR)
        bar.addView(ui.iconButton(R.drawable.ic_camera, "Envoyer une photo") {
            ui.menu("Envoyer une photo", listOf("Prendre une photo" to { share.takePhoto(conversation) },
                "Choisir une photo" to { share.pickPhoto(conversation) }))
        }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(48)))
        bar.addView(ui.iconButton(R.drawable.ic_clip, "Envoyer un fichier") { share.pickFile(conversation) },
            LinearLayout.LayoutParams(ui.dp(42), ui.dp(48)))
        input.hint = "Message"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        input.maxLines = 4
        input.typeface = ui.regular
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        input.setTextColor(PaneViews.TEXT)
        input.setHintTextColor(PaneViews.DIM)
        input.background = null
        input.setPadding(ui.dp(4), ui.dp(8), ui.dp(8), ui.dp(9))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = problem.show(false)
        })
        bar.addView(input, ui.share(1f))
        bar.addView(ui.primary("Envoyer") { send() }.apply { minHeight = ui.dp(40); minimumHeight = ui.dp(40) },
            ui.wrap().apply { setMargins(0, ui.dp(5), ui.dp(6), ui.dp(5)) })
        return bar
    }

    /** The chat exists only while the plugin runs; called each time it starts. */
    fun attach() {
        bridge.chat?.store?.listener = this
        onChatChanged()
    }

    fun choose(id: String) {
        conversation = id
        problem.show(false)
        if (shown) setShown(true)
    }

    override fun setShown(shown: Boolean) {
        this.shown = shown
        bridge.chat?.store?.visible = if (shown) conversation else null
        if (shown) {
            bridge.clearChatNotification(conversation)
            draw()
        }
    }

    override fun onChatChanged() {
        handler.removeCallbacks(changed)
        handler.post(changed)
    }

    override fun refresh() {
        // Names, team colours and dates change without a message.
        if (++ticks % 10 == 0) draw() else drawHead()
    }

    private fun draw() {
        val chat = bridge.chat ?: return
        onUnread(chat.store.unreadTotal())
        if (!shown) return
        drawHead()
        val now = System.currentTimeMillis()
        val teams = HashMap<String, Int>()
        var previous: Long? = null
        adapter.update(chat.store.conversation(conversation).map { message ->
            val day = ChatLine.day(previous, message.time, now)
            previous = message.time
            val file = if (message.file.isEmpty()) null else File(message.file)
            Line(message, day, if (message.mine) PaneViews.WHITE else teams.getOrPut(message.author) { TeamColors.of(chat.teamOf(message.author)) },
                file?.let { if (it.isFile) it.length() else null })
        })
    }

    private fun drawHead() {
        val chat = bridge.chat ?: return
        title.say(nameOf(conversation))
        val others = chat.store.unreadTotal() - chat.store.unread(conversation)
        side.say(if (others > 0) "$others non lu${if (others > 1) "s" else ""} ailleurs" else shortHint(chat))
        side.setTextColor(if (others > 0) PaneViews.TEXT else PaneViews.DIM)
    }

    private fun nameOf(id: String): String {
        val chat = bridge.chat ?: return id
        val channel = MeshChat.channelOf(id) ?: return ChatText.nodeFromId(id)?.let { chat.nameOfSender(it) } ?: id
        return "Canal ${chat.channelName(channel)}"
    }

    private fun shortHint(chat: MeshChat): String {
        if (!bridge.isRadioReady()) return "lecture seule, pas de radio"
        val channel = MeshChat.channelOf(conversation) ?: return "message privé"
        return when {
            channel != chat.gatewayChannel -> "non relié à ATAK"
            bridge.chatOptions.mode() == MeshChat.Mode.TAK -> "relié, ATAK seulement"
            else -> "relié à ATAK"
        }
    }

    private fun hintFor(chat: MeshChat): String {
        if (!bridge.isRadioReady()) return "Radio non connectée. Tu peux lire, pas envoyer."
        val channel = MeshChat.channelOf(conversation) ?: return "Message privé, d'une radio à l'autre."
        if (channel != chat.gatewayChannel) return "Lu par toutes les radios qui ont ce canal. Non relié au chat d'ATAK."
        return when (bridge.chatOptions.mode()) {
            MeshChat.Mode.BOTH -> "Relié au chat « All Chat Rooms » d'ATAK. Lu par les utilisateurs d'ATAK et par ceux qui n'ont qu'une radio."
            MeshChat.Mode.TEXT -> "Relié à ATAK. Les messages partent en texte simple, lisible par toutes les radios."
            MeshChat.Mode.TAK -> "Relié à ATAK. Seuls les utilisateurs d'ATAK lisent tes messages (choix fait dans Réglages)."
        }
    }

    private fun send() {
        val chat = bridge.chat ?: return
        val refusal = chat.sendFromTab(conversation, input.text.toString())
        if (refusal == null) input.setText("") else {
            problem.text = refusal
            problem.show(true)
        }
    }

    private fun pickConversation() {
        val chat = bridge.chat ?: return
        val channels = bridge.getChannels().filter { it.role != Channel.Role.DISABLED }
            .map { MeshChat.channelConversation(it.index) }
        val known = chat.store.conversations()
        val ids = (channels + known.filter { MeshChat.channelOf(it) != null } + known + conversation).distinct()
        val items = ids.map { id ->
            val unread = chat.store.unread(id)
            val notes = listOfNotNull(
                if (unread > 0) "$unread non lu${if (unread > 1) "s" else ""}" else null,
                if (MeshChat.channelOf(id) == chat.gatewayChannel) "relié à ATAK" else null)
            Choice(nameOf(id), notes.joinToString(", "), id == conversation) { choose(id) }
        }
        ui.menuOf("Conversations", items + Choice("Écrire à quelqu'un…") { pickPerson() } +
            Choice("Effacer « ${nameOf(conversation)} »") { confirmClear() }, hintFor(chat))
    }

    private fun pickPerson() {
        val people = bridge.people().filter { it.info.user?.isUnmessagable != true }
        if (people.isEmpty()) {
            ui.inform("Écrire à quelqu'un", "Aucune autre radio n'a encore été entendue.")
            return
        }
        ui.menuOf("Écrire à…", people.map { Choice(it.name, it.ago()) { choose(ChatText.nodeId(it.id)) } })
    }

    private fun confirmClear() = ui.confirm("Effacer la conversation ?",
        "Les messages de « ${nameOf(conversation)} » seront effacés de cet appareil seulement. " +
            "Les photos et les fichiers restent dans le dossier atak/${AtakMeshtasticBridge.FILE_FOLDER}.", "Effacer") {
        bridge.chat?.store?.clear(conversation)
    }

    private fun onMessageTapped(message: ChatMessage) {
        if (message.file.isNotEmpty() || message.status == ChatStatus.RECEIVING) {
            onFileTapped(message)
            return
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>("Copier le texte" to { ui.copy("Message", message.text) })
        if (message.mine && message.status in listOf(ChatStatus.FAILED, ChatStatus.UNHEARD, ChatStatus.UNKNOWN)) {
            actions.add(0, "Renvoyer" to {
                bridge.chat?.sendFromTab(message.conversation, message.text)?.let { ui.inform("Message non envoyé", it) }
                Unit
            })
        }
        ui.menu("Message", actions)
    }

    private fun onFileTapped(message: ChatMessage) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (message.mine && message.status == ChatStatus.WAITING) actions.add("Arrêter l'envoi" to { bridge.files?.cancel(message); Unit })
        if (message.mine && message.status in listOf(ChatStatus.FAILED, ChatStatus.UNKNOWN)) actions.add("Renvoyer" to {
            bridge.files?.resend(message)?.let { ui.inform("Envoi impossible", it) }
            Unit
        })
        if (message.file.isNotEmpty()) {
            if (message.photo) {
                if (actions.isEmpty()) {
                    share.show(message)
                    return
                }
                actions.add("Voir la photo" to { share.show(message) })
            } else {
                actions.add("Ouvrir dans ATAK" to { share.importInAtak(message) })
                actions.add("Partager" to { share.share(message) })
            }
        }
        if (actions.isNotEmpty()) ui.menu(if (message.photo) "Photo" else message.text, actions)
    }

    /** Small versions of the photos in the list. */
    private val thumbnails = object : LruCache<String, Bitmap>(30) {
        override fun create(path: String): Bitmap? = Photos.read({ File(path).inputStream() }, 500)
    }

    /** [day] stands above the first message of a day; [size] is that of the file, null when it is gone. */
    private data class Line(val message: ChatMessage, val day: String?, val color: Int, val size: Long?)

    private inner class Messages : BaseAdapter() {
        private var items: List<Line> = emptyList()

        fun update(lines: List<Line>) {
            if (lines == items) return
            val old = items
            items = lines
            // Somebody reading further up is left there, unless the new message is their own.
            val follow = lines.size > old.size && (old.isEmpty() || lines.last().message.mine || list.lastVisiblePosition >= old.size - 1)
            val other = old.firstOrNull()?.message?.conversation != lines.firstOrNull()?.message?.conversation
            notifyDataSetChanged()
            if (follow || other) list.post { list.setSelection(items.size - 1) }
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? Row ?: Row()
            row.draw(items[position])
            return row
        }
    }

    private val clock = SimpleDateFormat("HH:mm", Locale.FRANCE)

    private inner class Row : LinearLayout(ui.context) {
        private val day = ui.label("", 12.5f, PaneViews.DIM, true)
        private val time = ui.label("", 13f, PaneViews.TIME)
        private val body = ui.label("", 15f)
        private val picture = ImageView(ui.context)
        private val strip = PieceStrip(ui.context)
        private val under = ui.label("", 12.5f)
        private val line = ui.line()

        init {
            orientation = VERTICAL
            day.background = ui.ruled()
            day.setPadding(ui.dp(PaneViews.SIDE), ui.dp(13), ui.dp(PaneViews.SIDE), ui.dp(6))
            addView(day, ui.across())
            line.gravity = Gravity.TOP
            line.addView(time, LinearLayout.LayoutParams(ui.dp(48), LinearLayout.LayoutParams.WRAP_CONTENT))
            val column = ui.column()
            column.addView(body, ui.across())
            column.baselineAlignedChildIndex = 0
            picture.scaleType = ImageView.ScaleType.CENTER_CROP
            column.addView(picture, ui.across(ui.dp(98)).apply { topMargin = ui.dp(5) })
            column.addView(strip, ui.across().apply { topMargin = ui.dp(6) })
            column.addView(under, ui.across().apply { topMargin = ui.dp(2) })
            line.addView(column, ui.share(1f))
            addView(line, ui.across())
        }

        fun draw(item: Line) {
            val message = item.message
            day.show(item.day != null)
            day.text = item.day?.replaceFirstChar { it.uppercase(Locale.FRANCE) }
            line.background = ui.ruled(fill = if (message.mine) PaneViews.MINE else PaneViews.BACK)
            line.setPadding(ui.dp(PaneViews.SIDE), ui.dp(7), ui.dp(PaneViews.SIDE), ui.dp(8))
            time.text = clock.format(Date(message.time))

            val photo = if (message.photo && item.size != null) thumbnails.get(message.file) else null
            picture.show(photo != null)
            picture.setImageBitmap(photo)
            picture.contentDescription = if (photo != null) "Photo" else null

            val text = SpannableStringBuilder()
            ui.span(text, if (message.mine) "Moi" else message.author, true, item.color)
            when {
                photo != null -> {}
                message.photo -> text.append(" photo")
                message.file.isNotEmpty() -> {
                    text.append(" ")
                    val at = text.length
                    text.append(" ")
                    text.setSpan(ImageSpan(ui.icon(R.drawable.ic_document), ImageSpan.ALIGN_BASELINE), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    text.append(" ").append(message.text)
                }
                message.status == ChatStatus.RECEIVING -> text.append(" photo ou fichier en route")
                else -> text.append(" ").append(message.text)
            }
            body.text = text

            val pieces = if (message.status == ChatStatus.RECEIVING) bridge.files?.pieces(message) else null
            strip.show(pieces != null)
            if (pieces != null) strip.pieces = pieces

            val state = ChatLine.under(message, item.size)
            under.show(state != null)
            if (state != null) {
                under.text = state.text
                under.setTextColor(when (state.tone) {
                    ChatLine.Tone.PLAIN -> PaneViews.DIM
                    ChatLine.Tone.WARNING -> PaneViews.WARNING
                    ChatLine.Tone.BAD -> PaneViews.BAD
                })
            }
        }
    }
}
