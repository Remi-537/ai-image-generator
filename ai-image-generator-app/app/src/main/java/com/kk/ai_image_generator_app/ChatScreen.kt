package com.kk.ai_image_generator_app

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged

import java.net.HttpURLConnection
import java.net.URI
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

import org.json.JSONArray
import org.json.JSONObject

// 样式取自 chat-demo v0.1.4 的 MobileHeader、Welcome、ChatInput、Sider 和消息操作栏。
// 原始图标的 MIT 许可证随应用保存在 assets/licenses/chat-demo.txt。
internal class ChatScreen(
    private val activity: MainActivity,
    private val repository: ChatRepository,
    private val onBack: () -> Unit,
    private val onAttach: (Boolean) -> Unit
) : FrameLayout(activity) {
    private val ink = 0xff0f1115.toInt()
    private val hint = 0xffadb2b8.toInt()
    private val muted = 0xff61666b.toInt()
    private val blue = 0xff3964fe.toInt()
    private val border = 0xffe5e5e5.toInt()
    private val selection = 0xffecf2ff.toInt()
    private val thinOverlay = 0xff172440.toInt()
    private val tap = ColorStateList.valueOf(0x100f1115)
    private val markdown by lazy { ChatMarkdown(context) }

    private val page = column().apply { setBackgroundColor(Color.WHITE) }
    private val header = row().apply { setPadding(dp(10), dp(8), dp(10), 0) }
    private val menu = icon(R.drawable.ic_chat_menu, "打开历史侧栏", 20, 44) { openHistory() }
    private val title = label("", 14).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTypeface(typeface, Typeface.BOLD)
    }
    private val greeting = label("今天有什么可以帮到你？", 20).apply {
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
    }
    private val messages = column().apply { setPadding(dp(16), 0, dp(16), dp(12)) }
    private val thread = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(messages, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val attachments = row()
    private val attachmentStrip = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(attachments, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        visibility = GONE
    }
    private val input = AppCompatEditText(context).apply {
        background = null
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        gravity = Gravity.TOP or Gravity.START
        setTextColor(ink)
        setHintTextColor(this@ChatScreen.hint)
        hint = "请输入消息"
        textSize = 16f
        minHeight = dp(60)
        maxLines = 7
        setPadding(dp(16), dp(12), dp(12), 0)
    }
    private val think = mode("深度思考", R.drawable.ic_chat_think)
    private val search = mode("联网搜索", R.drawable.ic_chat_search)
    private val imageModeButton = mode("图片生成", R.drawable.ic_chat_image).apply {
        setOnClickListener { setMode(!imageMode) }
    }
    private val settings = icon(R.drawable.ic_chat_settings, "图片参数", 18, 32) {
        parametersOpen = !parametersOpen
        renderParameters()
    }
    private val attach = icon(R.drawable.ic_chat_attach, "添加图片或文件", 16, 34)
    private val microphone = icon(R.drawable.ic_chat_mic, "语音输入", 16, 34) { voiceInput() }
    private val cancelVoice = icon(android.R.drawable.ic_menu_close_clear_cancel, "取消语音", 15, 30) { cancelVoice() }
    private val jump = icon(R.drawable.ic_chat_send, "回到最新消息", 18, 40) { scrollToEnd() }.apply {
        rotation = 180f
        visibility = GONE
        background = rounded(Color.WHITE, 20, border)
        elevation = dp(3).toFloat()
    }
    private val send = icon(R.drawable.ic_chat_send, "发送", 16, 34) { submit() }
    private val parameters = row().apply { visibility = GONE }
    private val progress = label("", 12, muted).apply {
        setPadding(dp(16), dp(4), dp(16), dp(4))
        visibility = GONE
    }
    private val notice = label("内容由 AI 生成，请仔细甄别", 11, muted).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(6), 0, dp(6))
    }
    private val draftFiles = mutableListOf<ChatAttachment>()
    private val draftPhotos = mutableListOf<String>()
    private val conversations = mutableListOf<ChatConversation>()
    private val turns = mutableListOf<ChatTurn>()
    private val replyLabels = mutableMapOf<String, LinearLayout>()
    private val reasoningOpen = mutableMapOf<String, Boolean>()
    private val sourceIcons = LruCache<String, Bitmap>(64)
    private val sourceIconLoads = mutableMapOf<String, MutableList<WeakReference<ImageView>>>()
    private val unavailableIcons = mutableSetOf<String>()
    private val sourceIconRequests = Executors.newFixedThreadPool(2)
    private val turnViews = mutableMapOf<String, View>()
    private val pendingAttachments = mutableListOf<PendingAttachment>()
    private val uploadOrders = mutableMapOf<String, Int>()
    private var nextUploadOrder = 1
    private val drafts = mutableMapOf<String?, Pair<List<ChatAttachment>, List<String>>>()
    private val imageVersions = mutableMapOf<String, String>()
    private var conversation: String? = null
    private var historyCursor: String? = null
    private var messageCursor: String? = null
    private var firstOpen = true
    private var foreground = false
    private var epoch = 0
    private var loading = false
    private var loadingHistory = false
    private var sending = false
    private var uploading = false
    private var recording: ChatRecording? = null
    private var transcription: ReplyStream? = null
    private var audio: ReplyStream? = null
    private var requestingMicrophone = false
    private var restoringDraft = false
    private val voiceTimeout = Runnable { if (recording != null) voiceInput() }
    private var modeChanging = false
    private var imageMode = false
    private var imageBusy = false
    private var editingTurn: String? = null
    private var editingText = ""
    private var focusEditor = false
    private var parametersOpen = false
    private var family = "original"
    private var direction = "source"
    private var resolution = "1K"
    private var lastRequest: Pair<String, String>? = null
    private var stream: ReplyStream? = null
    private val refreshReply = Runnable { if (foreground) loadThread() }
    private val pollImages = Runnable { refreshImages() }

    private val overlay = FrameLayout(context).apply { visibility = GONE }
    private val blurred = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
    private val shade = View(context).apply {
        contentDescription = "关闭历史侧栏"
        setOnClickListener { closeHistory() }
    }
    private val drawer = column().apply {
        setPadding(dp(12), dp(6), dp(12), 0)
        setBackgroundColor(0xfff9fafb.toInt())
        elevation = dp(8).toFloat()
        isClickable = true
        accessibilityPaneTitle = "历史对话"
    }
    private var drawerProgress = 0f
    private var drawerMotion: ValueAnimator? = null
    private var drawerOpen = false

    private class ReplyStream(val id: String) {
        val cancelled = AtomicBoolean(false)
        @Volatile var connection: HttpURLConnection? = null
    }

    private class PendingAttachment(val uri: Uri, val name: String, val picture: Boolean, val order: Int) {
        var failure: String? = null
        var active = false
    }

    init {
        isFocusableInTouchMode = true
        addView(page, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        header.addView(menu, LinearLayout.LayoutParams(dp(44), dp(44)))
        header.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        header.addView(icon(R.drawable.ic_chat_return, "返回工具", 20, 44, onBack))
        header.addView(icon(R.drawable.ic_chat_new, "开启新对话", 20, 44) { newChat() })
        page.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, dp(60)))
        val body = FrameLayout(context).apply {
            addView(thread, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(greeting, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            })
            addView(jump, LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(12)
            })
        }
        page.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        page.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        page.addView(composer(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        })
        page.addView(notice, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        attach.setOnClickListener { onAttach(imageMode) }
        input.doAfterTextChanged {
            if (!restoringDraft) repository.saveDraft(conversation, it.toString())
            updateSend()
        }
        input.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_ENTER || event.isShiftPressed ||
                (input.text?.let(BaseInputConnection::getComposingSpanStart) ?: -1) >= 0 || !send.isEnabled
                || (!imageMode && runningReply() != null)) false else {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) submit()
                true
            }
        }
        ViewCompat.setOnReceiveContentListener(input, arrayOf("image/*", "application/*", "text/uri-list")) { _, content ->
            val split = content.partition { item -> item.uri?.scheme == "content" }
            split.first?.clip?.let { clip ->
                addAttachments(List(clip.itemCount) { clip.getItemAt(it).uri })
            }
            split.second
        }
        thread.setOnScrollChangeListener { _, _, _, _, _ -> updateJump() }
        updateComposer()
        updateThread()

        overlay.addView(blurred, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay.addView(shade, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay.addView(drawer, LayoutParams(0, MATCH_PARENT, Gravity.LEFT))
        addView(overlay, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun composer() = column().apply {
        background = rounded(Color.WHITE, 24, border)
        elevation = dp(2).toFloat()
        clipToOutline = true
        addView(attachmentStrip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(12), dp(12), dp(12), 0)
        })
        addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(parameters, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(10), dp(4), dp(10), dp(4))
        })
        addView(row().apply {
            setPadding(dp(8), dp(5), dp(8), dp(10))
            addView(think, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)))
            addView(search, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginStart = dp(4) })
            addView(imageModeButton, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginStart = dp(4) })
            addView(settings, LinearLayout.LayoutParams(dp(32), dp(34)))
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(cancelVoice)
            addView(microphone)
            addView(attach)
            addView(send)
            addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) {
                    val compact = right - left < dp(415) || resources.configuration.fontScale > 1.15f
                    think.text = if (compact) "" else "深度思考"
                    search.text = if (compact) "" else "联网搜索"
                    view.requestLayout()
                }
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun resume() {
        if (foreground) return
        foreground = true
        if (firstOpen) {
            firstOpen = false
            conversation = repository.selected()
            restoreDraft()
        }
        loadHistory()
        if (!sending && !modeChanging) loadThread(keepPosition = turns.isNotEmpty())
    }

    fun pause() {
        foreground = false
        removeCallbacks(pollImages)
        removeCallbacks(refreshReply)
        stopWatching()
        stopAudio()
        cancelVoice()
    }

    fun addAttachments(files: List<Uri>) {
        if (files.isEmpty() || loading || sending || modeChanging) return
        val pictures = imageMode
        val count = if (pictures) draftPhotos.size else draftFiles.size
        if (count + files.size + pendingAttachments.size > 8) {
            feedback("每条消息最多添加 8 个附件")
            return
        }
        for (uri in files) {
            val entry = PendingAttachment(uri, repository.attachmentName(uri), pictures, nextUploadOrder++)
            pendingAttachments.add(entry)
            uploadAttachment(entry)
        }
    }

    private fun uploadAttachment(entry: PendingAttachment) {
        entry.active = true
        entry.failure = null
        feedback("")
        updateAttachments()
        val failed: (String) -> Unit = { message ->
            if (entry in pendingAttachments) {
                entry.active = false
                entry.failure = message
                feedback(message)
                updateAttachments()
            }
        }
        if (entry.picture) {
            request({ repository.uploadAsset(entry.uri) }, {
                if (pendingAttachments.remove(entry)) {
                    uploadOrders[it] = entry.order
                    draftPhotos.add(it)
                    draftPhotos.sortBy { asset -> uploadOrders[asset] ?: 0 }
                }
                updateAttachments()
            }, failed)
        } else {
            request({ repository.uploadAttachment(entry.uri) }, {
                if (pendingAttachments.remove(entry)) {
                    uploadOrders[it.id] = entry.order
                    draftFiles.add(it)
                    draftFiles.sortBy { attachment -> uploadOrders[attachment.id] ?: 0 }
                }
                updateAttachments()
            }, failed)
        }
    }

    private fun updateAttachments() {
        attachments.removeAllViews()
        if (imageMode) {
            for ((index, id) in draftPhotos.withIndex()) {
                pictureChip(attachments, "/assets/$id", "参考图 " + (index + 1), remove = {
                    draftPhotos.removeAt(index)
                    updateAttachments()
                })
            }
        } else {
            for ((index, attachment) in draftFiles.withIndex()) {
                val photo = attachment.thumbnail
                if (photo != null) {
                    pictureChip(attachments, photo, attachment.name, remove = {
                        draftFiles.removeAt(index)
                        updateAttachments()
                    })
                } else {
                    fileCard(attachments, attachment.name, null, remove = {
                        draftFiles.removeAt(index)
                        updateAttachments()
                    })
                }
            }
        }
        for (entry in pendingAttachments) {
            fileCard(attachments, entry.name, entry,
                remove = { pendingAttachments.remove(entry); updateAttachments() })
        }
        uploading = pendingAttachments.any { it.active }
        attachmentStrip.visibility = if (attachments.childCount == 0) GONE else VISIBLE
        updateSend()
    }

    private fun fileCard(parent: LinearLayout, name: String, pending: PendingAttachment?,
                         remove: (() -> Unit)? = null, open: ((View) -> Unit)? = null) {
        val card = row().apply {
            setPadding(dp(10), 0, dp(4), 0)
            background = rounded(0xfff7f8fa.toInt(), 14, border)
            layoutParams = LinearLayout.LayoutParams(dp(152), dp(54)).apply { marginEnd = dp(6) }
            if (open != null) setOnClickListener { open(it) }
        }
        when {
            pending?.active == true -> card.addView(ProgressBar(context).apply {
                contentDescription = "正在添加附件"
            }, LinearLayout.LayoutParams(dp(18), dp(18)))
            pending?.failure != null -> card.addView(icon(R.drawable.ic_chat_regenerate, "重试上传", 16, 28) {
                uploadAttachment(pending)
            })
            else -> card.addView(icon(android.R.drawable.ic_menu_save, "文件", 16, 24))
        }
        card.addView(label(name, 13).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(5), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (remove != null) {
            card.addView(icon(android.R.drawable.ic_menu_close_clear_cancel, "移除$name", 14, 30, remove))
        }
        parent.addView(card)
    }

    private fun restoreDraft() {
        restoringDraft = true
        input.setText(repository.draft(conversation))
        input.setSelection(input.length())
        restoringDraft = false
        drafts[conversation]?.let { (files, photos) ->
            draftFiles.addAll(files)
            draftPhotos.addAll(photos)
        }
    }

    private fun voiceInput() {
        val active = recording
        if (active == null) {
            requestingMicrophone = true
            updateSend()
            activity.requestChatMicrophone()
            return
        }
        recording = null
        active.stop()
        removeCallbacks(voiceTimeout)
        val request = ReplyStream("transcription")
        transcription = request
        val start = input.selectionStart.coerceAtLeast(0)
        val end = input.selectionEnd.coerceAtLeast(start)
        feedback("正在转写…")
        updateSend()
        request({
            val file = active.write(context.cacheDir)
            try {
                repository.transcribe(file) { connection -> bind(request, connection) }
            } finally {
                file.delete()
            }
        }, { text ->
            if (transcription === request) {
                transcription = null
                val rangeStart = start.coerceAtMost(input.length())
                input.text?.replace(rangeStart, end.coerceAtMost(input.length()), text)
                input.requestFocus()
                input.setSelection((rangeStart + text.length).coerceAtMost(input.length()))
                context.getSystemService(InputMethodManager::class.java).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                feedback(if (text.isBlank()) "未识别到文字" else "")
                updateSend()
            }
        }, { message ->
            if (transcription === request) {
                transcription = null
                feedback(message)
                updateSend()
            }
        })
    }

    fun microphonePermission(granted: Boolean) {
        if (!requestingMicrophone) return
        requestingMicrophone = false
        if (granted) {
            try {
                stopAudio()
                recording = ChatRecording()
                postDelayed(voiceTimeout, 112_000)
                feedback("正在录音…")
            } catch (_: RuntimeException) {
                feedback("无法使用麦克风")
            }
        } else {
            feedback("无法使用麦克风，请检查权限")
        }
        updateSend()
    }

    private fun bind(request: ReplyStream, connection: HttpURLConnection) {
        request.connection = connection
        if (request.cancelled.get()) {
            connection.disconnect()
            throw java.io.IOException("请求已取消")
        }
    }

    private fun cancelVoice() {
        val active = recording != null || transcription != null
        recording?.stop()
        recording = null
        transcription?.let(::cancelStream)
        transcription = null
        removeCallbacks(voiceTimeout)
        if (active) feedback("")
        updateSend()
    }

    private fun cancelStream(request: ReplyStream) {
        request.cancelled.set(true)
        request.connection?.let(activity::disconnectChat)
    }

    private fun updateComposer() {
        imageModeButton.isSelected = imageMode
        tintMode(imageModeButton)
        think.visibility = if (imageMode) GONE else VISIBLE
        search.visibility = if (imageMode) GONE else VISIBLE
        settings.visibility = if (imageMode) VISIBLE else GONE
        attach.contentDescription = if (imageMode) "添加参考图" else "添加图片或文件"
        input.hint = if (imageMode) "描述要生成或修改的图片" else "请输入消息"
        renderParameters()
        updateAttachments()
    }

    private fun updateSend() {
        val block = loading || sending || uploading || modeChanging
        val voiceBusy = requestingMicrophone || recording != null || transcription != null
        val stopping = !imageMode && runningReply() != null
        imageModeButton.isEnabled = !block && pendingAttachments.isEmpty() && !voiceBusy
        input.isEnabled = !loading && !sending
        attach.isEnabled = !loading && !sending && !modeChanging
        microphone.isEnabled = !loading && !sending && !requestingMicrophone && transcription == null
        microphone.setImageResource(if (recording == null) R.drawable.ic_chat_mic else R.drawable.ic_chat_stop)
        microphone.contentDescription = if (recording == null) "语音输入" else "结束录音"
        cancelVoice.visibility = if (recording != null || transcription != null) VISIBLE else GONE
        send.contentDescription = if (imageMode) "生成图片" else if (stopping) "停止" else "发送"
        send.setImageResource(if (stopping) R.drawable.ic_chat_stop else R.drawable.ic_chat_send)
        send.isEnabled = !block && !voiceBusy && pendingAttachments.isEmpty() && when {
            imageMode -> !imageBusy && !input.text.isNullOrBlank()
            stopping -> true
            else -> !input.text.isNullOrBlank() || draftFiles.isNotEmpty()
        }
        send.background = pill(blue, 17)
        send.imageTintList = ColorStateList.valueOf(Color.WHITE)
        send.alpha = if (send.isEnabled) 1f else 0.4f
    }

    private fun submit() {
        if (!send.isEnabled) return
        val text = input.text.toString().trim()
        if (imageMode) {
            submitImage(text)
            return
        }
        runningReply()?.let { reply ->
            request({ repository.stop(reply.id) }, { updateReply(it); stopWatching() })
            return
        }
        val body = JSONObject().put("text", text).put("attachmentIds", JSONArray(draftFiles.map { it.id }))
            .put("thinking", think.isSelected).put("search", search.isSelected)
        beginSend { id ->
            val payload = identified(id + "/messages", body)
            request({ repository.send(id, payload) }, {
                draftFiles.clear()
                input.text?.clear()
                sent()
            }, ::sendFailed)
        }
    }

    private fun submitImage(text: String, previous: ChatImage? = null) {
        if (sending || uploading || loading || modeChanging || imageBusy) return
        if (text.isEmpty() || text.length > 600) {
            feedback("请输入 1 至 600 个字符的图片要求")
            return
        }
        val body = JSONObject().put("text", text)
            .put("assetIds", JSONArray(if (previous == null) draftPhotos.toList() else emptyList<String>()))
            .put("editJobId", previous?.id)
            .put("ratio", previous?.ratio ?: OutputSize.outputRatio(family, direction))
            .put("resolution", previous?.resolution ?: resolution)
        beginSend { id ->
            val payload = identified(id + "/images", body)
            request({ repository.sendImage(id, payload) }, { submitted ->
                imageMode = true
                imageBusy = submitted.pending
                if (previous == null) {
                    draftPhotos.clear()
                    input.text?.clear()
                } else {
                    val index = turns.indexOfFirst { it.image?.id == previous.id || it.imageVersions.any { version ->
                        version.id == previous.id
                    } }
                    if (index >= 0) {
                        val turn = turns[index]
                        val versions = turn.imageVersions.ifEmpty { listOfNotNull(turn.image) }
                        turns[index] = turn.copy(text = submitted.prompt, image = submitted,
                            imageVersions = listOf(submitted) + versions.filter { it.id != submitted.id })
                        imageVersions.remove(turn.id)
                    }
                    editingTurn = null
                    updateThread()
                }
                sent(keepPosition = previous != null)
            }, ::sendFailed)
        }
    }

    private fun identified(scope: String, body: JSONObject): JSONObject {
        val signature = scope + body.toString()
        val id = lastRequest?.takeIf { it.first == signature }?.second ?: UUID.randomUUID().toString()
        lastRequest = signature to id
        return body.put("clientRequestId", id)
    }

    private fun beginSend(action: (String) -> Unit) {
        sending = true
        feedback("正在提交…")
        updateSend()
        val selected = conversation
        if (selected != null) action(selected) else request(repository::create, {
            conversation = it.id
            repository.remember(it.id)
            repository.saveDraft(it.id, input.text.toString())
            repository.saveDraft(null, "")
            drafts.remove(null)
            conversations.add(0, it)
            action(it.id)
        }, ::sendFailed)
    }

    private fun sent(keepPosition: Boolean = false) {
        lastRequest = null
        sending = false
        feedback("")
        updateComposer()
        loadThread(keepPosition)
        loadHistory()
    }

    private fun sendFailed(message: String) {
        sending = false
        feedback(message)
        updateSend()
    }

    private fun newChat() {
        if (sending || uploading || modeChanging) return
        selectConversation(null)
    }

    private fun selectConversation(selected: String?) {
        if (sending || uploading || modeChanging) return
        epoch++
        cancelVoice()
        stopAudio()
        if (conversation != null) drafts[conversation] = draftFiles.toList() to draftPhotos.toList()
        if (selected == null) {
            repository.saveDraft(null, "")
            drafts.remove(null)
        }
        stopWatching()
        removeCallbacks(pollImages)
        removeCallbacks(refreshReply)
        conversation = selected
        repository.remember(selected)
        turns.clear()
        imageVersions.clear()
        draftFiles.clear()
        draftPhotos.clear()
        pendingAttachments.clear()
        messageCursor = null
        imageMode = false
        imageBusy = false
        editingTurn = null
        parametersOpen = false
        family = "original"
        direction = "source"
        resolution = "1K"
        lastRequest = null
        loading = false
        restoreDraft()
        feedback("")
        updateComposer()
        updateThread()
        closeHistory()
        loadThread()
    }

    private fun loadThread(keepPosition: Boolean = false, anchor: Pair<String, Int>? = null, branchChanged: Boolean = false) {
        val id = conversation ?: return
        if (loading) return
        loading = true
        updateSend()
        if (turns.isEmpty()) feedback("正在读取会话…")
        request({
            val page = repository.messages(id)
            page to repository.context(id)
        }, { (page, state) ->
            val latestTurns = page.items.asReversed()
            val overlap = turns.indexOfFirst { old -> latestTurns.any { it.id == old.id } }
            val earlier = if (!branchChanged && overlap > 0) turns.take(overlap) else emptyList()
            turns.clear()
            turns.addAll(earlier)
            turns.addAll(latestTurns)
            if (earlier.isEmpty()) messageCursor = page.next
            imageMode = state.imageMode
            applyImageContext(state)
            loading = false
            feedback("")
            updateComposer()
            updateThread(scroll = !keepPosition)
            anchor?.let { (id, offset) ->
                thread.post { turnViews[id]?.let { thread.scrollTo(0, it.top - offset) } }
            }
            watchReply()
            scheduleImages()
        }, {
            loading = false
            feedback(it, { loadThread(keepPosition) })
            updateSend()
        })
    }

    private fun loadOlder(cursor: String) {
        val id = conversation ?: return
        if (loading) return
        loading = true
        updateSend()
        request({ repository.messages(id, cursor) }, {
            val height = messages.height
            val offset = thread.scrollY
            turns.addAll(0, it.items.asReversed())
            messageCursor = it.next
            loading = false
            updateThread()
            updateSend()
            thread.post { thread.scrollTo(0, offset + messages.height - height) }
        }, {
            loading = false
            updateSend()
            feedback(it)
        })
    }

    private fun loadHistory(cursor: String? = null) {
        if (loadingHistory) return
        loadingHistory = true
        // 列表跨会话共享，切换会话时仍可接收已发出的列表请求。
        activity.chatWork({ repository.conversations(cursor) }, {
            if (!isAttachedToWindow) return@chatWork
            loadingHistory = false
            if (cursor == null) conversations.clear()
            conversations.addAll(it.items.filter { entry -> conversations.none { row -> row.id == entry.id } })
            historyCursor = it.next
            updateTitle()
            if (drawerOpen) renderHistory()
        }, {
            loadingHistory = false
            if (isAttachedToWindow) feedback(it, { loadHistory(cursor) })
        })
    }

    private fun setMode(next: Boolean, done: () -> Unit = {}) {
        if (sending || uploading || loading || modeChanging) return
        val id = conversation
        if (id == null || imageMode == next) {
            imageMode = next
            done()
            updateComposer()
            return
        }
        modeChanging = true
        updateSend()
        request({ repository.mode(id, next) }, {
            modeChanging = false
            imageMode = next
            done()
            updateComposer()
        }, {
            modeChanging = false
            feedback(it)
            updateSend()
        })
    }

    private fun editPrompt(turn: ChatTurn, image: ChatImage) {
        if (imageBusy || sending || uploading || modeChanging) return
        editingTurn = turn.id
        editingText = image.prompt
        focusEditor = true
        updateThread()
    }

    private fun applyImageContext(state: ChatContext) {
        imageBusy = state.generating
    }

    private fun scheduleImages() {
        removeCallbacks(pollImages)
        if (foreground && (imageBusy || turns.any { it.image?.pending == true })) postDelayed(pollImages, 2500)
    }

    private fun refreshImages() {
        val id = conversation ?: return
        if (!foreground) return
        val pending = turns.mapNotNull { it.image?.takeIf(ChatImage::pending)?.id }
        request({ pending.associateWith(repository::image) to repository.context(id) }, { (images, state) ->
            val changed = images.any { (id, image) -> turns.firstOrNull { it.image?.id == id }?.image != image }
            for (index in turns.indices) {
                val turn = turns[index]
                images[turn.image?.id]?.let { image ->
                    turns[index] = turn.copy(image = image,
                        imageVersions = turn.imageVersions.map { if (it.id == image.id) image else it })
                }
            }
            applyImageContext(state)
            updateAttachments()
            if (changed) updateThread(scroll = !thread.canScrollVertically(1))
            scheduleImages()
        }, {
            feedback(it)
            scheduleImages()
        })
    }

    private fun runningReply() = turns.firstNotNullOfOrNull { it.reply?.takeIf(ChatReply::pending) }

    private fun watchReply() {
        val reply = runningReply() ?: return
        if (!foreground || stream?.id == reply.id) return
        stopWatching()
        val current = ReplyStream(reply.id)
        stream = current
        request({
            repository.events(reply.id, {
                current.connection = it
                if (current.cancelled.get()) it.disconnect()
            }) { event, data ->
                if (!current.cancelled.get() && event != "error") {
                    post { if (stream === current) applyReplyEvent(event, data) }
                }
                !current.cancelled.get() && event != "error"
            }
        }, { streamClosed(current) }, { streamClosed(current) })
    }

    private fun applyReplyEvent(event: String, data: JSONObject) {
        val current = turns.firstNotNullOfOrNull { it.reply?.takeIf { reply -> reply.id == data.optString("replyId") } }
            ?: return
        val revision = data.optLong("revision")
        if (revision < current.revision) return
        if (event == "delta") {
            if (revision > current.revision) {
                updateReply(current.copy(text = current.text + data.optString("text"), revision = revision))
            }
        } else {
            val reply = ChatRepository.reply(data)
            updateReply(reply)
            if (!reply.pending) stopWatching()
        }
    }

    private fun updateReply(reply: ChatReply) {
        val index = turns.indexOfFirst { it.reply?.id == reply.id }
        if (index == -1) return
        turns[index] = turns[index].copy(reply = reply)
        val atEnd = nearEnd()
        if (reply.pending) {
            replyLabels[reply.id]?.let { renderReplyContent(it, reply) }
            if (atEnd) scrollToEnd()
        } else {
            updateThread(scroll = atEnd)
        }
        updateSend()
    }

    private fun streamClosed(closed: ReplyStream) {
        if (stream !== closed) return
        stream = null
        if (foreground && runningReply() != null) postDelayed(refreshReply, 1000)
    }

    private fun stopWatching() {
        val cancelled = stream ?: return
        stream = null
        cancelled.cancelled.set(true)
        cancelled.connection?.let(activity::disconnectChat)
    }

    private fun <T> request(action: () -> T, success: (T) -> Unit, failure: (String) -> Unit = { feedback(it) }) {
        val requestEpoch = epoch
        activity.chatWork(action, {
            if (isAttachedToWindow && epoch == requestEpoch) success(it)
        }, {
            if (isAttachedToWindow && epoch == requestEpoch) failure(it)
        })
    }

    private fun updateTitle() {
        title.text = conversations.firstOrNull { it.id == conversation }?.title
            ?: turns.firstOrNull()?.text?.take(28).orEmpty()
    }

    private fun updateThread(scroll: Boolean = false) {
        updateTitle()
        greeting.visibility = if (conversation == null) VISIBLE else GONE
        thread.visibility = if (conversation == null) GONE else VISIBLE
        val offset = thread.scrollY
        messages.removeAllViews()
        replyLabels.clear()
        turnViews.clear()
        messageCursor?.let { cursor ->
            messages.addView(chip("加载更早的消息", "加载更早的消息") { loadOlder(cursor) })
        }
        for (turn in turns) {
            val marker = View(context)
            turnViews[turn.id] = marker
            messages.addView(marker, LinearLayout.LayoutParams(1, 0))
            val references = row().apply { gravity = Gravity.END }
            val shownImage = turn.imageVersions.find { it.id == imageVersions[turn.id] } ?: turn.image
            shownImage?.base?.let { id ->
                pictureChip(references, ChatImage.path(id, "thumbnail"), "本轮底图", ChatImage.path(id, "preview"))
            }
            shownImage?.assets?.forEachIndexed { index, id ->
                pictureChip(references, "/assets/$id", "本轮参考图 " + (index + 1))
            }
            for (attachment in turn.attachments) {
                val path = attachment.thumbnail
                if (path == null) fileCard(references, attachment.name, null,
                    open = { activity.downloadChatAttachment(attachment, it) })
                else pictureChip(references, path, attachment.name, path.replace("variant=thumbnail", "variant=original"))
            }
            if (references.childCount > 0) {
                messages.addView(HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(references, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END))
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            }
            if (shownImage != null) {
                renderImageQuestion(turn, shownImage)
                renderImage(shownImage)
            } else {
                if (turn.text.isNotEmpty()) addBubble(turn.text)
                renderQuestionActions(turn)
            }
            turn.reply?.let { renderReply(turn, it) }
        }
        if (scroll) scrollToEnd() else thread.post { thread.scrollTo(0, offset); updateJump() }
    }

    private fun renderReply(turn: ChatTurn, reply: ChatReply) {
        val response = column()
        renderReplyContent(response, reply)
        replyLabels[reply.id] = response
        messages.addView(response, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        if (reply.pending) return
        val actions = row()
        if (reply.text.isNotBlank()) {
            val copy = icon(R.drawable.ic_chat_copy, "复制", 16, 36)
            copy.setOnClickListener {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(null, reply.text))
                copy.setImageResource(R.drawable.ic_chat_check)
                copy.postDelayed({ copy.setImageResource(R.drawable.ic_chat_copy) }, 1000)
            }
            actions.addView(copy)
            actions.addView(icon(if (audio?.id == reply.id) R.drawable.ic_chat_stop else R.drawable.ic_chat_speaker,
                if (audio?.id == reply.id) "停止朗读" else "朗读", 16, 36) { readAloud(reply) })
        }
        actions.addView(icon(R.drawable.ic_chat_regenerate, "重新生成", 16, 36) { retryReply(turn.id) })
        if (reply.sources.isNotEmpty()) {
            messages.addView(chip("${reply.sources.size} 个来源", "来源") { showSources(reply.sources) })
        }
        if (turn.replies.size > 1) {
            val version = turn.replies.indexOfFirst { it.id == reply.id }
            actions.addView(branchSwitcher(version, turn.replies.size, "回答版本") { index ->
                chooseTurn(turn.id, turn.id, turn.replies[index].id)
            }, 0)
        }
        if (reply.canContinue && turns.lastOrNull()?.id == turn.id) {
            actions.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            actions.addView(chip("继续生成", "继续生成") { continueReply(turn, reply) })
        }
        messages.addView(actions)
    }

    private fun renderReplyContent(target: LinearLayout, reply: ChatReply) {
        target.removeAllViews()
        val process = reply.process.ifEmpty {
            buildList {
                if (reply.reasoning.isNotBlank()) add(ChatProcessStep("thinking", "", reply.reasoning, emptyList()))
                reply.steps.forEach { add(ChatProcessStep("search", "", it, emptyList())) }
            }
        }
        val hasThinking = reply.thinking || process.any { it.kind == "thinking" }
        val showProcess = process.isNotEmpty() || (reply.pending && hasThinking)
        if (showProcess) renderProcess(target, reply, process, hasThinking)
        if (reply.text.isNotBlank()) target.addView(column().apply { markdown.render(this, reply.text, reply.sources) })
        if (reply.text.isBlank() || reply.status == "FAILED" || reply.status == "STOPPED" || reply.status == "INTERRUPTED") {
            if (reply.pending && !showProcess) {
                target.addView(row().apply {
                    addView(ProgressBar(context), LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(8) })
                    addView(label(replyText(reply), 13, replyColor(reply)))
                })
            } else if (!reply.pending) {
                target.addView(label(replyText(reply), 13, muted))
            }
        }
    }

    private fun renderProcess(target: LinearLayout, reply: ChatReply, process: List<ChatProcessStep>, thinking: Boolean) {
        val area = column().apply { setPadding(0, 0, 0, dp(10)) }
        val expanded = reasoningOpen[reply.id] ?: reply.pending
        if (thinking) {
            val last = process.lastOrNull()
            val title = when {
                reply.pending && reply.text.isBlank() && last?.state == "pending" ->
                    if (last.kind == "browse") "正在浏览网页" else "正在搜索"
                reply.pending && reply.text.isBlank() -> "正在思考"
                reply.thinkingMillis != null -> "已思考（用时 ${maxOf(1, (reply.thinkingMillis + 500) / 1000)} 秒）"
                else -> "已思考"
            }
            area.addView(row().apply {
                minimumHeight = dp(34)
                addView(processIcon(R.drawable.ic_chat_think, blue))
                addView(label(title, 16, muted).apply { setPadding(dp(6), 0, dp(5), 0) })
                addView(processIcon(R.drawable.ic_chat_chevron).apply { rotation = if (expanded) 90f else 0f })
                contentDescription = title + if (expanded) "，收起过程" else "，展开过程"
                setOnClickListener {
                    reasoningOpen[reply.id] = !expanded
                    renderReplyContent(target, reply)
                }
            })
        }
        if (!thinking || expanded) {
            process.forEachIndexed { index, step ->
                when (step.kind) {
                    "thinking" -> area.addView(thoughtRow(step.text, reply.pending && reply.text.isBlank() && index == process.lastIndex))
                    "browse" -> area.addView(browseRow(step))
                    else -> area.addView(searchRow(step))
                }
            }
        }
        target.addView(area)
    }

    private fun thoughtRow(content: String, active: Boolean) = object : FrameLayout(context) {
        private val rail = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rail.color = 0xffdfe2e7.toInt()
            canvas.drawRect(dp(7).toFloat(), dp(22).toFloat(), dp(8).toFloat(), height.toFloat(), rail)
            rail.color = if (active) blue else 0xff858d98.toInt()
            canvas.drawCircle(dp(7).toFloat() + 0.5f, dp(15).toFloat(), dp(2).toFloat(), rail)
        }
    }.apply {
        setWillNotDraw(false)
        addView(column().apply {
            setPadding(dp(22), dp(4), 0, dp(5))
            markdown.render(this, content, fontSize = 14, color = muted, linksEnabled = false)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun searchRow(step: ChatProcessStep) = row().apply {
        val title = when (step.state) {
            "pending" -> if (step.text.isBlank()) "正在搜索" else "正在搜索 ${step.text}"
            "failed" -> "搜索失败"
            "stopped" -> "搜索已停止"
            else -> if (step.sources.isNotEmpty()) "搜索到 ${step.sources.size} 个网页" else step.text.ifBlank { "未找到网页" }
        }
        minimumHeight = dp(32)
        addView(processIcon(R.drawable.ic_chat_magnifier))
        addView(label(title, 14, muted).apply {
            setPadding(dp(6), 0, dp(5), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { weight = if (step.state == "pending") 1f else 0f })
        if (step.sources.isNotEmpty() && step.state != "pending") {
            addSourceMarks(this, step.sources)
            setOnClickListener { showSources(step.sources) }
        }
    }

    private fun browseRow(step: ChatProcessStep) = row().apply {
        gravity = Gravity.TOP
        setPadding(0, dp(5), 0, dp(5))
        addView(processIcon(R.drawable.ic_chat_document), LinearLayout.LayoutParams(dp(16), dp(16)).apply { topMargin = dp(3) })
        val caption = when (step.state) {
            "pending" -> "正在浏览网页"
            "failed" -> "网页浏览失败"
            "stopped" -> "浏览已停止"
            else -> "浏览 ${step.sources.size} 个页面"
        }
        val links = SpannableStringBuilder(caption)
        step.sources.filter { it.url.startsWithHttp() }.forEach { source ->
            links.append("  ")
            val start = links.length
            links.append(source.title.ifBlank { source.url }).append(" ↗")
            links.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = openSource(source.url)

                override fun updateDrawState(ds: android.text.TextPaint) {
                    ds.color = muted
                    ds.isUnderlineText = true
                }
            }, start, links.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        addView(label("", 14, muted).apply {
            text = links
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(dp(6), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun processIcon(resource: Int, color: Int = muted) = ImageView(context).apply {
        layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun addSourceMarks(target: LinearLayout, sources: List<ChatSource>) {
        sources.take(4).forEachIndexed { index, source ->
            val view = ImageView(context).apply {
                setImageResource(R.drawable.ic_chat_source_link)
                background = rounded(0xfff0f2f5.toInt(), 9)
                clipToOutline = true
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            target.addView(view, LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                if (index > 0) marginStart = -dp(3)
            })
            val url = source.icon
            if (!url.startsWith("https://") || url in unavailableIcons) return@forEachIndexed
            sourceIcons.get(url)?.let { bitmap ->
                view.setImageBitmap(bitmap)
                return@forEachIndexed
            }
            val requesting = sourceIconLoads[url]
            if (requesting != null) {
                requesting.add(WeakReference(view))
                return@forEachIndexed
            }
            sourceIconLoads[url] = mutableListOf(WeakReference(view))
            sourceIconRequests.execute {
                val bitmap = runCatching {
                    val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
                    try {
                        connection.connectTimeout = 3000
                        connection.readTimeout = 3000
                        connection.inputStream.use(BitmapFactory::decodeStream)
                    } finally {
                        connection.disconnect()
                    }
                }.getOrNull()
                post {
                    val views = sourceIconLoads.remove(url).orEmpty()
                    if (bitmap == null) unavailableIcons.add(url) else {
                        sourceIcons.put(url, bitmap)
                        views.forEach { it.get()?.setImageBitmap(bitmap) }
                    }
                }
            }
        }
    }

    private fun renderQuestionActions(turn: ChatTurn) {
        val actions = row().apply { gravity = Gravity.END }
        if (turn.text.isNotBlank()) {
            val copy = icon(R.drawable.ic_chat_copy, "复制提问", 16, 34)
            copy.setOnClickListener {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, turn.text))
                copy.setImageResource(R.drawable.ic_chat_check)
                copy.postDelayed({ copy.setImageResource(R.drawable.ic_chat_copy) }, 1000)
            }
            actions.addView(copy)
        }
        actions.addView(icon(R.drawable.ic_chat_edit, "编辑提问", 16, 34) { editQuestion(turn) })
        if (turn.questionVersions.size > 1) {
            val selected = turn.questionVersions.indexOfFirst { it.id == turn.id }
            actions.addView(branchSwitcher(selected, turn.questionVersions.size, "提问版本") { index ->
                chooseTurn(turn.id, turn.questionVersions[index].id, null)
            })
        }
        messages.addView(actions)
    }

    private fun showSources(sources: List<ChatSource>) {
        AlertDialog.Builder(context).setTitle("来源")
            .setItems(sources.map { it.title.ifBlank { it.url } }.toTypedArray()) { _, index ->
                openSource(sources[index].url)
            }.setNegativeButton("关闭", null).show()
    }

    private fun openSource(url: String) {
        if (url.startsWithHttp()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { feedback("无法打开链接") }
    }

    private fun branchSwitcher(index: Int, count: Int, title: String, choose: (Int) -> Unit) = row().apply {
        addView(icon(R.drawable.ic_chat_chevron, "上一$title", 14, 28) { choose(index - 1) }.apply {
            rotation = 180f
            isEnabled = index > 0
            alpha = if (isEnabled) 1f else 0.35f
        })
        addView(label("${index + 1}/$count", 14, muted))
        addView(icon(R.drawable.ic_chat_chevron, "下一$title", 14, 28) { choose(index + 1) }.apply {
            isEnabled = index < count - 1
            alpha = if (isEnabled) 1f else 0.35f
        })
    }

    private fun chooseTurn(previous: String, next: String, replyId: String?) {
        turnChange(previous) {
            repository.select(next, replyId)
            next
        }
    }

    private fun editQuestion(turn: ChatTurn) {
        if (loading || sending || runningReply() != null) return
        val editor = inputField(turn.text)
        val dialog = AlertDialog.Builder(context).setTitle("编辑提问").setView(editor)
            .setNegativeButton("取消", null).setPositiveButton("重新发送", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = editor.text.toString().trim()
            if (text.isBlank() && turn.attachments.isEmpty()) return@setOnClickListener
            val body = JSONObject().put("text", text).put("editMessageId", turn.id)
                .put("thinking", think.isSelected).put("search", search.isSelected)
            dialog.dismiss()
            turnChange(turn.id) { id ->
                repository.send(id, identified("$id/edit/${turn.id}", body)).messageId
            }
        }
    }

    private fun inputField(value: String) = EditText(context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setText(value)
        setSelection(length())
        maxLines = 8
    }

    private fun turnChange(previous: String, action: (String) -> String) {
        val id = conversation ?: return
        if (loading || sending || runningReply() != null) return
        stopAudio()
        val offset = (turnViews[previous]?.top ?: thread.scrollY) - thread.scrollY
        sending = true
        updateSend()
        request({ action(id) }, { next ->
            sending = false
            lastRequest = null
            loadThread(keepPosition = true, anchor = next to offset, branchChanged = true)
        }, ::sendFailed)
    }

    private fun continueReply(turn: ChatTurn, reply: ChatReply) {
        turnChange(turn.id) {
            repository.continueReply(reply.id, identified(reply.id + "/continue", JSONObject()))
            turn.id
        }
    }

    private fun readAloud(reply: ChatReply) {
        val same = audio?.id == reply.id
        stopAudio()
        if (same) {
            updateThread()
            return
        }
        val playback = ReplyStream(reply.id)
        audio = playback
        updateThread()
        request({
            repository.audio(reply.id, { bind(playback, it) }) { input ->
                playChatAudio(input) { playback.cancelled.get() }
            }
        }, { finishAudio(playback) }, { error -> finishAudio(playback, error) })
    }

    private fun stopAudio() {
        audio?.let(::cancelStream)
        audio = null
    }

    private fun finishAudio(playback: ReplyStream, error: String = "") {
        if (audio !== playback) return
        audio = null
        if (error.isNotEmpty()) feedback(error)
        updateThread()
    }

    private fun replyText(reply: ChatReply) =
        when (reply.status) {
            "STOPPED" -> "已停止"
            "FAILED" -> "回复生成失败"
            "INTERRUPTED" -> "回复已中断"
            else -> if (reply.reasoningReceived) "深度思考中…" else "等待回复…"
        }

    private fun replyColor(reply: ChatReply) = when {
        reply.text.isNotBlank() || !reply.pending -> ink
        reply.reasoningReceived -> blue
        else -> muted
    }

    private fun retryReply(message: String) {
        turnChange(message) { id ->
            val body = JSONObject().put("thinking", think.isSelected).put("search", search.isSelected)
            repository.retry(message, identified("$id/$message/replies", body))
            message
        }
    }

    private fun renderImageQuestion(turn: ChatTurn, image: ChatImage) {
        if (editingTurn == turn.id) {
            val editor = EditText(context).apply {
                background = rounded(selection, 16)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setTextColor(ink)
                textSize = 15f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                filters = arrayOf(android.text.InputFilter.LengthFilter(600))
                maxLines = 6
                contentDescription = "编辑本轮图片要求"
                setText(editingText)
                setSelection(length())
                doAfterTextChanged { editingText = it.toString() }
            }
            messages.addView(editor, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            messages.addView(row().apply {
                gravity = Gravity.END
                addView(icon(R.drawable.ic_photo_remove, "取消编辑", 18, 42) {
                    editingTurn = null
                    updateThread()
                })
                addView(icon(R.drawable.ic_chat_send, "重新发送本轮图片要求", 18, 42) {
                    submitImage(editingText.trim(), image)
                }.apply { imageTintList = ColorStateList.valueOf(blue) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)))
            if (focusEditor) {
                focusEditor = false
                editor.post { editor.requestFocus() }
            }
            return
        }
        addBubble(image.prompt)
        messages.addView(row().apply {
            gravity = Gravity.END
            if (turn.image?.pending == false) {
                addView(icon(R.drawable.ic_chat_edit, "编辑本轮图片要求", 18, 42) { editPrompt(turn, image) })
            }
            if (turn.imageVersions.size > 1) {
                val version = turn.imageVersions.size - turn.imageVersions.indexOf(image)
                addView(icon(R.drawable.ic_chat_versions, "图片版本，第 $version 版", 18, 42) {
                    chooseImageVersion(turn, image)
                }.apply { imageTintList = ColorStateList.valueOf(blue) })
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun chooseImageVersion(turn: ChatTurn, current: ChatImage) {
        val versions = turn.imageVersions
        val names = Array(versions.size) { index -> "第 " + (versions.size - index) + " 版" }
        AlertDialog.Builder(context).setTitle("图片版本")
            .setSingleChoiceItems(names, versions.indexOf(current)) { dialog, index ->
                imageVersions[turn.id] = versions[index].id
                dialog.dismiss()
                updateThread()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun renderImage(image: ChatImage) {
        val content = column()
        if (image.complete) {
            val tile = ImageView(context).apply {
                contentDescription = "预览生成图片"
                background = rounded(selection, 16)
                clipToOutline = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setOnClickListener { activity.previewChatImage(image.path("thumbnail"), image.path("preview")) }
            }
            val available = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(32)
            val maxWidth = minOf(dp(264), available.coerceAtLeast(dp(120)))
            content.addView(tile, LinearLayout.LayoutParams(maxWidth, dp(156)))
            activity.thumbnail(tile, image.path("thumbnail")) { bitmap ->
                val scale = minOf(maxWidth.toFloat() / bitmap.width, dp(310).toFloat() / bitmap.height)
                tile.layoutParams = LinearLayout.LayoutParams(
                    (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1))
            }
        } else {
            content.addView(row().apply {
                if (image.pending) addView(ProgressBar(context).apply {
                    indeterminateTintList = ColorStateList.valueOf(blue)
                }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
                addView(label(
                    when (image.status) {
                        "QUEUED" -> "等待生成"
                        "REWRITING" -> "正在优化提示词"
                        "GENERATING" -> "正在生成图片"
                        "SAVING" -> "正在保存图片"
                        else -> image.error ?: "图片生成失败"
                    }, 14
                ))
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
        }
        if (!image.pending) {
            content.addView(row().apply {
                if (image.complete) {
                    val download = icon(R.drawable.ic_chat_download, "下载原图", 18, 42)
                    download.setOnClickListener { activity.downloadChatImage(image, download) }
                    addView(download)
                } else {
                    addView(icon(R.drawable.ic_chat_regenerate, "重试图片生成", 17, 42) { submitImage(image.prompt, image) })
                }
                if (image.rewrittenPrompt != null) addView(icon(R.drawable.ic_chat_prompt, "查看实际提示词", 18, 42) {
                    AlertDialog.Builder(context).setTitle("实际提示词").setMessage(image.rewrittenPrompt)
                        .setPositiveButton("关闭", null).show()
                })
            })
        }
        messages.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
    }

    private fun renderParameters() {
        parameters.removeAllViews()
        parameters.visibility = if (imageMode && parametersOpen) VISIBLE else GONE
        if (parameters.visibility == GONE) return
        val families = linkedMapOf("original" to "自动", "1:1" to "1:1", "4:3" to "4:3", "16:9" to "16:9")
        val resolutions = linkedMapOf("1K" to "1K", "2K" to "2K")
        val directions = linkedMapOf("landscape" to "横屏", "portrait" to "竖屏")
        val directionsWithSource = if (family == "original") linkedMapOf("source" to "自动") + directions else directions
        fun addSelector(label: String, choices: Map<String, String>, selected: String, choose: (String) -> Unit) {
            val control = activity.choice(choices, selected, label, choose)
            if (label == "横竖屏" && family == "1:1") control.isEnabled = false
            parameters.addView(column().apply {
                addView(label(label, 12, muted))
                addView(control, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(3) })
        }
        addSelector("画幅", families, family) {
            family = it
            if (family != "original" && direction == "source") direction = "landscape"
            renderParameters()
        }
        addSelector("分辨率", resolutions, resolution) { resolution = it }
        addSelector("横竖屏", directionsWithSource, direction.takeIf { it in directionsWithSource } ?: "landscape") {
            direction = it
        }
    }

    private fun pictureChip(
        group: LinearLayout,
        path: String,
        name: String,
        preview: String = path,
        remove: (() -> Unit)? = null
    ) {
        val photo = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = name
            setOnClickListener { activity.previewChatImage(path, preview) }
        }
        val tile = FrameLayout(context).apply {
            background = rounded(selection, 12)
            clipToOutline = true
            addView(photo, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (remove != null) {
                addView(label("×", 16).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "移除" + name
                    background = pill(Color.WHITE, 10)
                    setOnClickListener { remove() }
                }, LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END))
            }
        }
        group.addView(tile, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(6) })
        activity.thumbnail(photo, path)
    }

    private fun chip(value: String, description: String, action: () -> Unit): TextView = label(value, 13).apply {
        maxLines = 1
        maxWidth = dp(185)
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(9), 0, dp(9), 0)
        contentDescription = description
        background = pill(selection, 14)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) }
    }

    private fun feedback(message: String, retry: (() -> Unit)? = null) {
        progress.text = message
        progress.visibility = if (message.isEmpty()) GONE else VISIBLE
        progress.setOnClickListener(if (retry == null) null else OnClickListener { retry() })
    }

    private fun scrollToEnd() {
        thread.post { thread.scrollTo(0, messages.height); updateJump() }
    }

    private fun nearEnd() = messages.height - thread.height - thread.scrollY < dp(54)

    private fun updateJump() {
        jump.visibility = if (conversation != null && !nearEnd()) VISIBLE else GONE
    }

    private fun addBubble(value: String) {
        val bubble = label(value, 16).apply {
            background = rounded(0xffeff6ff.toInt(), 22)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            maxWidth = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(100)
        }
        messages.addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.END
            topMargin = dp(12)
        })
    }

    private fun openHistory() {
        if (drawerOpen) return
        val width = (width * 0.7f).toInt()
        if (width == 0) return
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        drawerOpen = true
        drawer.layoutParams = LayoutParams(width, MATCH_PARENT, Gravity.LEFT)
        renderHistory()
        if (overlay.visibility != VISIBLE && Build.VERSION.SDK_INT < 31) {
            val image = Bitmap.createBitmap((page.width / 12).coerceAtLeast(1),
                (page.height / 12).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            page.draw(Canvas(image).apply {
                scale(image.width.toFloat() / page.width, image.height.toFloat() / page.height)
            })
            blurred.setImageBitmap(image)
        }
        page.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        overlay.visibility = VISIBLE
        moveDrawer(1f)
    }

    private fun renderHistory() {
        drawer.removeAllViews()
        drawer.addView(row().apply {
            addView(label("历史对话", 20, blue).apply {
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(8), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(icon(R.drawable.ic_chat_panel, "关闭历史侧栏", 16, 36) { closeHistory() })
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
        val create = label("开启新对话", 14).apply {
            gravity = Gravity.CENTER
            background = pill(Color.WHITE, 20)
            elevation = dp(2).toFloat()
            setOnClickListener { newChat() }
        }
        drawer.addView(create, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)).apply { topMargin = dp(16) })
        val list = column()
        drawer.addView(ScrollView(context).apply { addView(list) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(16) })
        for (entry in conversations) {
            list.addView(historyRow(entry.title, entry.id == conversation) { selectConversation(entry.id) })
        }
        historyCursor?.let { cursor -> list.addView(historyRow("加载更多", false) { loadHistory(cursor) }) }
    }

    private fun historyRow(name: String, selected: Boolean, onSelect: () -> Unit) = label(name, 14).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        minHeight = dp(42)
        setPadding(dp(10), 0, dp(10), 0)
        background = pill(if (selected) selection else Color.TRANSPARENT, 10)
        setOnClickListener { onSelect() }
    }

    fun closeHistory(): Boolean {
        if (!drawerOpen) return overlay.visibility == VISIBLE
        drawerOpen = false
        moveDrawer(0f)
        return true
    }

    private fun moveDrawer(target: Float) {
        drawerMotion?.cancel()
        val panelWidth = drawer.layoutParams.width
        val applyProgress = { progress: Float ->
            drawerProgress = progress
            drawer.translationX = (progress - 1f) * panelWidth
            shade.setBackgroundColor((thinOverlay and 0x00ffffff) or ((41 * progress).toInt() shl 24))
            if (Build.VERSION.SDK_INT >= 31) {
                page.setRenderEffect(if (progress <= 0f) null else
                    RenderEffect.createBlurEffect(dp(7) * progress, dp(7) * progress, Shader.TileMode.CLAMP))
            } else {
                blurred.alpha = progress
            }
            if (progress == 0f && !drawerOpen) {
                overlay.visibility = GONE
                blurred.setImageDrawable(null)
                page.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        }
        applyProgress(drawerProgress)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            applyProgress(target)
            return
        }
        drawerMotion = ValueAnimator.ofFloat(drawerProgress, target).apply {
            duration = 230L
            interpolator = PathInterpolator(0.2f, 0.65f, 0.25f, 1f)
            addUpdateListener { applyProgress(it.animatedValue as Float) }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        pause()
        sourceIconRequests.shutdownNow()
        drawerMotion?.cancel()
        blurred.setImageDrawable(null)
        super.onDetachedFromWindow()
    }

    private fun mode(name: String, resource: Int) = label(name, 13).apply {
        gravity = Gravity.CENTER
        contentDescription = name
        TooltipCompat.setTooltipText(this, name)
        setPadding(dp(8), 0, dp(8), 0)
        compoundDrawablePadding = dp(4)
        val glyph = context.getDrawable(resource)?.apply {
            setBounds(0, 0, dp(14), dp(14))
            setTint(ink)
        }
        setCompoundDrawablesRelative(glyph, null, null, null)
        background = pill(Color.WHITE, 17, border)
        setOnClickListener {
            isSelected = !isSelected
            tintMode(this)
        }
    }

    private fun tintMode(view: TextView) {
        view.background = pill(if (view.isSelected) selection else Color.WHITE, 17,
            if (view.isSelected) 0xffc4d2fe.toInt() else border)
    }

    private fun icon(resource: Int, name: String, size: Int, frame: Int, action: (() -> Unit)? = null) =
        ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(frame), dp(frame))
            contentDescription = name
            TooltipCompat.setTooltipText(this, name)
            background = pill(Color.TRANSPARENT, frame / 2)
            imageTintList = ColorStateList.valueOf(ink)
            setImageResource(resource)
            val pad = dp((frame - size) / 2)
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (action != null) setOnClickListener { action() }
        }

    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun label(value: String, size: Int, color: Int = ink) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color)
        includeFontPadding = false
    }

    private fun rounded(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun pill(fill: Int, radius: Int, stroke: Int? = null) =
        RippleDrawable(tap, rounded(fill, radius, stroke), rounded(Color.WHITE, radius))

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
