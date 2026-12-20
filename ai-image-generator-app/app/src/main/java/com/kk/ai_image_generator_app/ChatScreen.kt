package com.kk.ai_image_generator_app

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

import androidx.appcompat.widget.TooltipCompat
import androidx.core.widget.doAfterTextChanged

// 样式取自 chat-demo v0.1.4 的 MobileHeader、Welcome、ChatInput、Sider 和消息操作栏。
// 原始图标的 MIT 许可证随应用保存在 assets/licenses/chat-demo.txt。
internal class ChatScreen(
    context: Context,
    private val onBack: () -> Unit,
    private val onAttach: () -> Unit
) : FrameLayout(context) {
    private val ink = 0xff0f1115.toInt()
    private val hint = 0xffadb2b8.toInt()
    private val muted = 0xff61666b.toInt()
    private val blue = 0xff3964fe.toInt()
    private val border = 0xffe5e5e5.toInt()
    private val selection = 0xffecf2ff.toInt()
    private val thinOverlay = 0xff172440.toInt()
    private val tap = ColorStateList.valueOf(0x100f1115)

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
    private val input = EditText(context).apply {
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
    private val search = mode("智能搜索", R.drawable.ic_chat_search)
    private val send = icon(R.drawable.ic_chat_send, "发送", 16, 34) { addMessage() }
    private val notice = label("内容由 AI 生成，请仔细甄别", 11, muted).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(6), 0, dp(6))
    }
    private val draftNames = mutableListOf<String>()
    private val sampleTitle = "客厅西晒与窗帘搭配"
    private val sampleReply = "米灰遮光布帘搭配暖白纱\n\n暖白纱会柔化窗边强光。外层选中等偏厚的米灰布料，和棕色沙发及浅木地板更协调。\n\n1. 日常：纱帘合拢，布帘左右半开。\n2. 西晒时：合上外层布帘，减少直射。"
    private val conversations = mutableListOf(PreviewConversation(sampleTitle, sample = true))
    private var conversation: PreviewConversation? = null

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

    private class PreviewConversation(val title: String, val sample: Boolean = false) {
        val turns = mutableListOf<Pair<String, List<String>>>()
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
        }
        page.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        page.addView(composer(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        })
        page.addView(notice, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        input.doAfterTextChanged { updateSend() }
        updateSend()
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
        addView(row().apply {
            setPadding(dp(12), dp(5), dp(12), dp(12))
            addView(think, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)))
            addView(search, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginStart = dp(10) })
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(icon(R.drawable.ic_chat_mic, "语音输入", 16, 34).apply { isEnabled = false })
            addView(icon(R.drawable.ic_chat_attach, "上传文件", 16, 34, onAttach))
            addView(send, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(6) })
            addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) {
                    val compact = right - left < dp(312) ||
                        (right - left < dp(360) && resources.configuration.fontScale > 1.15f)
                    think.text = if (compact) "" else "深度思考"
                    search.text = if (compact) "" else "智能搜索"
                    view.requestLayout()
                }
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun addAttachments(names: List<String>) {
        draftNames.addAll(names)
        updateAttachments()
    }

    private fun updateAttachments() {
        attachments.removeAllViews()
        for ((index, name) in draftNames.withIndex()) {
            val chip = label("$name  ×", 12).apply {
                maxLines = 1
                maxWidth = dp(190)
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
                contentDescription = "移除$name"
                background = pill(selection, 16)
                setOnClickListener {
                    draftNames.removeAt(index)
                    updateAttachments()
                }
            }
            attachments.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, dp(34)).apply { marginEnd = dp(8) })
        }
        attachmentStrip.visibility = if (draftNames.isEmpty()) GONE else VISIBLE
        updateSend()
    }

    private fun updateSend() {
        send.isEnabled = input.text.isNotBlank() || draftNames.isNotEmpty()
        send.background = pill(blue, 17)
        send.imageTintList = ColorStateList.valueOf(Color.WHITE)
        send.alpha = if (send.isEnabled) 1f else 0.4f
    }

    private fun addMessage() {
        val value = input.text.toString().trim()
        if (value.isEmpty() && draftNames.isEmpty()) return
        val current = conversation ?: PreviewConversation(value.ifEmpty { draftNames.first() }.take(28)).also {
            conversations.add(0, it)
            conversation = it
        }
        current.turns += value to draftNames.toList()
        input.text.clear()
        draftNames.clear()
        updateAttachments()
        updateThread()
        thread.post { thread.fullScroll(FOCUS_DOWN) }
    }

    private fun newChat() {
        selectConversation(null)
    }

    private fun selectConversation(selected: PreviewConversation?) {
        conversation = selected
        draftNames.clear()
        input.text.clear()
        updateAttachments()
        updateThread()
        closeHistory()
    }

    private fun updateThread() {
        val current = conversation
        val empty = current == null
        title.text = current?.title.orEmpty()
        greeting.visibility = if (empty) VISIBLE else GONE
        thread.visibility = if (empty) GONE else VISIBLE
        messages.removeAllViews()
        if (current?.sample == true) {
            addBubble("这间客厅下午西晒，布帘和纱帘怎么搭配？")
            messages.addView(label(sampleReply, 16).apply {
                setLineSpacing(dp(4).toFloat(), 1f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(24) })
            messages.addView(row().apply {
                addView(icon(R.drawable.ic_chat_copy, "复制", 16, 36) { }.apply {
                    setOnClickListener {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText(null, sampleReply))
                        setImageResource(R.drawable.ic_chat_check)
                        postDelayed({ setImageResource(R.drawable.ic_chat_copy) }, 1000)
                    }
                })
                addView(icon(R.drawable.ic_chat_regenerate, "重新生成", 16, 36).apply {
                    isEnabled = false
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        for ((value, files) in current?.turns.orEmpty()) {
            if (files.isNotEmpty()) addBubble(files.joinToString("\n"))
            if (value.isNotEmpty()) addBubble(value)
        }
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
        list.addView(label("今天", 14, muted).apply { setPadding(dp(10), dp(6), dp(10), dp(4)) })
        for (entry in conversations) {
            list.addView(historyRow(entry.title, entry === conversation) { selectConversation(entry) })
        }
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
        drawerMotion?.cancel()
        blurred.setImageDrawable(null)
        super.onDetachedFromWindow()
    }

    private fun mode(name: String, resource: Int) = label(name, 13).apply {
        gravity = Gravity.CENTER
        contentDescription = name
        TooltipCompat.setTooltipText(this, name)
        setPadding(dp(12), 0, dp(12), 0)
        compoundDrawablePadding = dp(4)
        val glyph = context.getDrawable(resource)?.apply {
            setBounds(0, 0, dp(14), dp(14))
            setTint(ink)
        }
        setCompoundDrawablesRelative(glyph, null, null, null)
        background = pill(Color.WHITE, 17, border)
        setOnClickListener {
            isSelected = !isSelected
            background = pill(if (isSelected) selection else Color.WHITE, 17,
                if (isSelected) 0xffc4d2fe.toInt() else border)
        }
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
