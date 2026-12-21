package com.kk.ai_image_generator_app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private val ink by lazy { getColor(R.color.curtain_ink) }
    private val muted by lazy { getColor(R.color.curtain_muted) }
    private val paper by lazy { getColor(R.color.curtain_canvas) }
    private val surface by lazy { getColor(R.color.curtain_surface) }
    private val line by lazy { getColor(R.color.curtain_line) }
    private val primary by lazy { getColor(R.color.curtain_primary) }
    private val accentSurface by lazy { getColor(R.color.curtain_accent_surface) }
    private val uploadSurface = Color.rgb(255, 252, 247)
    private val blueRipple = ColorStateList.valueOf(0x18245CB3)
    private val ratios = linkedMapOf("original" to "沿用照片", "1:1" to "1:1", "4:3" to "4:3",
        "3:4" to "3:4", "16:9" to "16:9", "9:16" to "9:16")
    private val ratioFamilies = listOf("original", "1:1", "4:3", "16:9")
    private val resolutions = linkedMapOf("1K" to "1K", "2K" to "2K")
    private val directions = linkedMapOf("source" to "跟随照片", "landscape" to "横屏", "portrait" to "竖屏")
    private val repo by lazy { CurtainRepository(applicationContext) }
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private val cacheWriter = Executors.newSingleThreadExecutor()
    private val bitmaps = object : LruCache<String, Bitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private lateinit var root: LinearLayout
    private val pageHost by lazy { FrameLayout(this) }
    private val navigation by lazy { BottomNavigation() }
    private var session: Session? = null
    private var jobs = emptyList<Job>()
    private var screen = Screen.LOGIN
    private var renderedScreen: Screen? = null
    private var pageSlide: AnimatorSet? = null
    private var viewerReturn: (() -> Unit)? = null
    private var detailId: String? = null
    private var compare = false
    private var draft = Draft()
    private var pickSlot: Slot? = null
    private var pendingDownload: File? = null
    private var syncing = false
    private var restoring = false
    private var more = false
    private var historyList: ListView? = null
    private var historyReturn: Pair<Draft, Int>? = null
    private var formScroll: ScrollView? = null
    private var chat: ChatScreen? = null
    private var onNetworkPermission: ((Boolean) -> Unit)? = null

    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val callback = onNetworkPermission
        onNetworkPermission = null
        callback?.invoke(granted)
    }

    private val photoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val slot = pickSlot
        pickSlot = null
        if (uri == null || slot == null || screen != Screen.FORM) return@registerForActivityResult
        val target = draft
        target.uploading = slot
        renderForm()
        authenticated({ account -> repo.upload(account, uri) }, {
            target.uploading = null
            when (slot) {
                Slot.SCENE -> {
                    target.scene = it
                    target.region = null
                }
                Slot.FABRIC -> target.fabric = it
                Slot.SHEER -> target.sheer = it
            }
            if (screen == Screen.FORM && draft === target) renderForm()
        }, {
            target.uploading = null
            if (screen == Screen.FORM && draft === target) renderForm()
            notify(it)
        })
    }

    private val saveDocument = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = pendingDownload
        pendingDownload = null
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && file != null && uri != null) {
            work({
                val output = contentResolver.openOutputStream(uri) ?: throw IOException("无法打开保存位置")
                output.use { target -> file.inputStream().use { it.copyTo(target) } }
            }, { notify("文件已保存") }, ::notify)
        }
    }

    private val chatAttachments = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (screen != Screen.CHAT) return@registerForActivityResult
        chat?.addAttachments(files)
    }

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (screen == Screen.CHAT) chat?.microphonePermission(granted)
    }

    internal fun requestChatMicrophone() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            chat?.microphonePermission(true)
        } else {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if ((screen == Screen.HISTORY || screen == Screen.DETAIL) && jobs.any { it.pending }) refresh()
            main.postDelayed(this, 4000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(paper)
            addView(pageHost, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(navigation, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(layout)
        ViewCompat.setOnApplyWindowInsetsListener(layout) { view, insets ->
            val padding = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
                or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (screen) {
                    Screen.VIEWER -> closeViewer()
                    Screen.DETAIL -> showHistory()
                    Screen.HISTORY -> backFromHistory()
                    Screen.FORM -> backFromForm()
                    Screen.CHAT -> if (chat?.closeHistory() != true) showHome()
                    Screen.ACCOUNT -> showHome()
                    else -> finish()
                }
            }
        })
        val account = repo.session()
        if (account == null) showLogin() else enter(account)
    }

    override fun onStart() {
        super.onStart()
        main.postDelayed(heartbeat, 4000)
    }

    override fun onResume() {
        super.onResume()
        chat?.resume()
        if (screen == Screen.HOME || screen == Screen.ACCOUNT || screen == Screen.HISTORY || screen == Screen.DETAIL) {
            refresh()
        }
    }

    override fun onStop() {
        main.removeCallbacks(heartbeat)
        chat?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        pageSlide?.cancel()
        chat?.pause()
        io.shutdownNow()
        cacheWriter.shutdown()
        super.onDestroy()
    }

    private fun enter(account: Session) {
        session = account
        repo.saveSession(account)
        jobs = emptyList()
        more = false
        syncing = false
        restoring = true
        showHome()
        authenticated({ repo.readHistory(it) }, { cached ->
            restoring = false
            merge(cached)
            more = cached.size >= 40
            if (screen == Screen.HISTORY) renderHistory()
            allowLocalNetwork { granted -> if (granted) refresh(report = true) }
        }, {
            restoring = false
            allowLocalNetwork { granted -> if (granted) refresh(report = true) }
        })
    }

    private fun leave() {
        chat?.pause()
        chat = null
        session = null
        repo.saveSession(null)
        jobs = emptyList()
        bitmaps.evictAll()
        viewerReturn = null
        draft = Draft()
        historyReturn = null
        compare = false
        detailId = null
        showLogin()
    }

    private fun showLogin(message: String = "") {
        screen = Screen.LOGIN
        clearPage()
        val (scroll, content) = column()
        root.addView(scroll)
        content.addView(text("帘景", 34, ink, true), spaced(28, 26))
        content.addView(text("员工登录", 21, ink, true), spaced(21))
        val name = input("员工账号", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        name.setAutofillHints(View.AUTOFILL_HINT_USERNAME)
        val password = input("密码", passwordType())
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        content.addView(name, spaced(12))
        content.addView(password, spaced(12))
        val error = text(message, 14, Color.rgb(149, 48, 38))
        content.addView(error, spaced(8))
        val progress = loadingBar("正在登录").apply { visibility = View.GONE }
        content.addView(progress, spaced(8))
        content.addView(button("登录", true) { control ->
            val user = name.text.toString().trim()
            val secret = password.text.toString()
            if (user.isEmpty() || secret.isEmpty()) {
                error.text = "请输入账号和密码"
                return@button
            }
            control.isEnabled = false
            error.text = ""
            allowLocalNetwork { granted ->
                if (granted) {
                    progress.visibility = View.VISIBLE
                    work({ repo.login(user, secret) }, ::enter, {
                        error.text = it
                        control.isEnabled = true
                        progress.visibility = View.GONE
                    })
                } else {
                    error.text = "未授权访问本地网络"
                    control.isEnabled = true
                }
            }
        }, spaced(16))
    }

    private fun showHome() {
        screen = Screen.HOME
        chat?.pause()
        chat = null
        historyReturn = null
        header("帘景")
        root.setBackgroundColor(surface)
        val (scroll, content) = column()
        val tools = LinearLayout(this)
        tools.addView(toolButton("窗帘试装台", R.drawable.ic_tool_curtain) { openForm(null) },
            LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginEnd = dp(10) })
        tools.addView(toolButton("AI 对话", R.drawable.ic_tool_chat, ::showChat),
            LinearLayout.LayoutParams(0, dp(58), 1f))
        content.addView(tools, spaced(0, 10))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun showChat() {
        val account = session ?: return
        screen = Screen.CHAT
        clearPage()
        root.setBackgroundColor(surface)
        val page = ChatScreen(this, ChatRepository(applicationContext, repo, account), ::showHome) { images ->
            chatAttachments.launch(if (images) arrayOf("image/jpeg", "image/png") else arrayOf("*/*"))
        }
        chat = page
        root.addView(page, LinearLayout.LayoutParams(-1, -1))
        allowLocalNetwork { granted ->
            if (granted && chat === page) page.resume()
        }
    }

    private fun openHistory() {
        historyReturn = draft to (formScroll?.scrollY ?: 0)
        showHistory()
    }

    private fun showHistory() {
        screen = Screen.HISTORY
        renderHistory()
        refresh()
    }

    private fun backFromHistory() {
        val destination = historyReturn
        if (destination == null) {
            openForm(null)
            return
        }
        historyReturn = null
        draft = destination.first
        screen = Screen.FORM
        renderForm(destination.second)
    }

    private fun renderHistory() {
        val old = historyList?.takeIf { it.isAttachedToWindow }
        val position = old?.firstVisiblePosition ?: 0
        val offset = old?.getChildAt(0)?.top ?: 0
        header("历史记录", ::backFromHistory)
        if (jobs.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                if (syncing || restoring) addView(loadingSpinner("正在同步方案"), LinearLayout.LayoutParams(dp(30), dp(30)))
                addView(text(if (syncing || restoring) "正在同步方案…" else "暂无方案", 16, muted).apply {
                    gravity = Gravity.CENTER
                }, spaced(0, 8))
            }
            root.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
            return
        }
        val list = ListView(this).apply {
            divider = ColorDrawable(line)
            dividerHeight = dp(1)
            clipToPadding = false
            setPadding(dp(20), dp(12), dp(20), dp(14))
        }
        val rows = jobs
        if (more) list.addFooterView(button("加载更早的方案") { refresh(report = true, older = true) }, null, false)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? HistoryRow ?: HistoryRow()
                row.bind(getItem(position))
                return row
            }
        }
        list.setSelectionFromTop(position.coerceAtMost(rows.lastIndex), offset)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        historyList = list
    }

    private inner class HistoryRow : LinearLayout(this@MainActivity) {
        private val photo = image("方案缩略图")
        private val title = text("", 16, ink, true)
        private val info = text("", 13, muted)

        init {
            val row = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            row.addView(photo, LayoutParams(dp(85), dp(62)))
            val description = LinearLayout(this@MainActivity).apply { orientation = VERTICAL }
            description.addView(title, spaced(3))
            description.addView(info)
            row.addView(description, LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
            addView(row, LayoutParams(-1, -2))
        }

        fun bind(job: Job) {
            title.text = if (job.parentId == null) status(job) else "修改方案 · " + status(job)
            info.text = date(job)
            thumbnail(photo, if (job.complete) job.image("thumbnail") else repo.asset(job.sceneId))
            setOnClickListener {
                detailId = job.id
                compare = false
                showDetail()
            }
        }
    }

    private fun refresh(report: Boolean = false, older: Boolean = false) {
        if (session == null || restoring || syncing || needsLocalNetwork() || (older && jobs.isEmpty())) return
        syncing = true
        val initial = jobs.isEmpty()
        if (initial && screen == Screen.HISTORY) renderHistory()
        val cursor = if (older) jobs.last().id else null
        val pending = if (older) emptyList() else jobs.filter { it.pending }.map { it.id }
        authenticated({ account ->
            val page = repo.history(account, cursor)
            val outsidePage = pending - page.map { it.id }.toSet()
            page to outsidePage.map { repo.detail(account, it) }
        }, { (page, updated) ->
            syncing = false
            val hadMore = more
            if (older || initial || page.size < 40) more = page.size == 40
            val currentStatus = selected()?.status
            val changed = merge(page + updated)
            if (changed) persist()
            if (screen == Screen.HISTORY && (changed || initial || hadMore != more)) renderHistory()
            if (screen == Screen.DETAIL && currentStatus != selected()?.status) showDetail()
        }, {
            syncing = false
            if (screen == Screen.HISTORY && initial) renderHistory()
            if (report) notify(it)
        })
    }

    private fun merge(updates: List<Job>): Boolean {
        val byId = jobs.associateBy { it.id }.toMutableMap()
        var changed = false
        for (job in updates) {
            val prior = byId[job.id]
            if (prior?.json?.toString() != job.json.toString() && (prior == null || prior.pending || !job.pending)) {
                byId[job.id] = job
                changed = true
            }
        }
        if (changed) jobs = byId.values.sortedWith(compareByDescending<Job> { it.createdAt }.thenByDescending { it.id })
        return changed
    }

    private fun persist() {
        val account = session ?: return
        val snapshot = jobs
        cacheWriter.execute {
            runCatching { repo.saveHistory(account, snapshot) }.onFailure {
                android.util.Log.w("帘景", "保存历史缓存失败", it)
            }
        }
    }

    private fun showAccount() {
        val account = session ?: return
        screen = Screen.ACCOUNT
        clearPage()
        val (scroll, content) = column()
        val name = text(account.name, 26, ink, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
        }
        content.addView(name, spaced(22, 20))
        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(surface)
                cornerRadius = dp(16).toFloat()
            }
            clipToOutline = true
        }
        settings.addView(accountAction("修改密码", R.drawable.ic_account_lock, true, ::changePassword),
            LinearLayout.LayoutParams(-1, dp(56)))
        settings.addView(accountAction("退出登录", R.drawable.ic_account_exit) {
            leave()
            work({ repo.logout(account) }, {}, {})
        }, LinearLayout.LayoutParams(-1, dp(56)))
        content.addView(settings, LinearLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun accountAction(label: String, icon: Int, arrow: Boolean = false, action: () -> Unit) =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = RippleDrawable(blueRipple, ColorDrawable(surface), null)
            addView(ImageView(this@MainActivity).apply {
                setImageResource(icon)
                setColorFilter(primary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(text(label, 15, ink), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
            if (arrow) addView(text("›", 22, muted).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            contentDescription = label
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener { action() }
        }

    private fun changePassword() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        val current = input("当前密码", passwordType())
        val next = input("新密码", passwordType())
        content.addView(current, spaced(8))
        content.addView(next, spaced(8))
        val dialog = AlertDialog.Builder(this).setTitle("修改密码").setView(content)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                save.isEnabled = false
                val currentValue = current.text.toString()
                val nextValue = next.text.toString()
                authenticated({ repo.changePassword(it, currentValue, nextValue) }, {
                    dialog.dismiss()
                    leave()
                    showLogin("密码已修改，请重新登录")
                }, {
                    save.isEnabled = true
                    notify(it)
                })
            }
        }
        dialog.show()
    }

    private fun openForm(parent: Job?, retry: Job? = null) {
        val source = retry ?: parent
        draft = Draft(parent = retry?.parentId ?: parent?.id, returnJobId = source?.id, scene = source?.sceneId,
            fabric = source?.fabricId, sheer = source?.sheerId,
            ratio = OutputSize.ratioFamily(source?.ratio ?: "original"),
            direction = OutputSize.direction(source?.ratio ?: "original"),
            resolution = OutputSize.resolutionTier(source?.resolution),
            prompt = source?.prompt.orEmpty(), region = retry?.region)
        screen = Screen.FORM
        formScroll = null
        renderForm()
    }

    private fun backFromForm() {
        val returnJobId = draft.returnJobId
        if (returnJobId == null) {
            showHome()
        } else {
            detailId = returnJobId
            compare = false
            showDetail(returning = true)
        }
    }

    private fun renderForm(offset: Int = formScroll?.takeIf { it.isAttachedToWindow }?.scrollY ?: 0) {
        val isPlacement = draft.returnJobId == null
        val title = if (isPlacement) "窗帘试装台" else if (draft.parent == null) "修改后重试" else "继续修改"
        header(title, ::backFromForm, action = if (isPlacement) "历史记录" else null, click = { openHistory() })
        val (scroll, content) = column()
        val base = scenePath()
        val parameters = LinearLayout(this)
        content.addView(text(if (draft.parent == null) "现场照片" else "当前效果图", 17, ink, true), spaced(9, 4))
        val scene = photoTile(Slot.SCENE, base, true)
        (scene.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(5)
        content.addView(scene)
        if (base != null) {
            content.addView(button(if (draft.region == null) "框选窗户" else "调整选区") { selectWindow(base) }, spaced(12))
        }
        val materials = LinearLayout(this)
        materials.addView(material(Slot.FABRIC, "布帘", draft.fabric), weighted(10))
        materials.addView(material(Slot.SHEER, "纱帘", draft.sheer), weighted(0))
        content.addView(materials, spaced(17))
        renderParameters(parameters)
        content.addView(parameters, spaced(13))
        content.addView(text("效果要求", 16, ink, true), spaced(7))
        val description = input("选填", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        description.minLines = 2
        description.maxLines = 6
        description.gravity = Gravity.TOP or Gravity.START
        description.filters = arrayOf(InputFilter.LengthFilter(600))
        description.setText(draft.prompt)
        description.doAfterTextChanged { draft.prompt = it?.toString().orEmpty() }
        content.addView(description, spaced(9))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        formScroll = scroll
        if (offset > 0) scroll.post { scroll.scrollTo(0, offset) }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
            setPadding(dp(20), dp(9), dp(20), dp(10))
        }
        if (draft.submitting) footer.addView(loadingBar("正在提交"), spaced(6))
        val generate = button(if (draft.submitting) "正在提交…" else "生成效果图", true) { submit() }
        generate.isEnabled = !draft.submitting && draft.uploading == null && draft.scene != null
        footer.addView(generate, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(footer)
    }

    private fun renderParameters(row: LinearLayout) {
        row.removeAllViews()
        val ratioOptions = ratioFamilies.associateWith { family ->
            val ratio = if (family == "original") family else OutputSize.outputRatio(family, draft.direction)
            ratios.getValue(ratio)
        }
        row.addView(parameter("画幅", ratioOptions, draft.ratio) {
            draft.ratio = it
            if (it != "original" && it != "1:1" && draft.direction == "source") draft.direction = "landscape"
            renderParameters(row)
        }, weighted(7))

        row.addView(parameter("分辨率", resolutions, draft.resolution) {
            draft.resolution = it
        }, weighted(7))

        val directionOptions = when (draft.ratio) {
            "1:1" -> emptyMap()
            "original" -> directions
            else -> directions.filterKeys { it != "source" }
        }
        row.addView(parameter("横竖屏", directionOptions, draft.direction, empty = "方形") {
            draft.direction = it
            renderParameters(row)
        }, weighted(0))
    }

    private fun parameter(
        label: String,
        options: Map<String, String>,
        current: String,
        empty: String = "",
        onPick: (String) -> Unit
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(label, 13, muted, true), spaced(5))
        val select = if (options.isEmpty()) button(empty) {}.apply {
            isEnabled = false
        } else choice(options, current, label, onPick)
        select.apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), 0)
            setSingleLine(true)
            setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        addView(select, LinearLayout.LayoutParams(-1, dp(46)))
    }

    private fun material(slot: Slot, label: String, id: String?): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val title = text(label, 16, ink, true).apply { gravity = Gravity.CENTER_VERTICAL }
            addView(title, LinearLayout.LayoutParams(-1, dp(44)))
            addView(photoTile(slot, id?.let(repo::asset), false))
        }
    }

    private fun photoTile(slot: Slot, path: String?, large: Boolean): View {
        val tile = FrameLayout(this).apply {
            background = outlined(uploadSurface, 7)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(if (large) 166 else 101))
        }
        val label = when (slot) {
            Slot.SCENE -> "现场照片"
            Slot.FABRIC -> "布帘"
            Slot.SHEER -> "纱帘"
        }
        val uploading = draft.uploading == slot
        if (uploading) {
            val spinner = loadingSpinner("正在上传" + label)
            tile.addView(spinner, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
            return tile
        }
        if (path == null) {
            val add = button("＋ 添加" + label) { pick(slot) }.apply {
                background = RippleDrawable(blueRipple, null, ColorDrawable(Color.WHITE))
                elevation = 0f
                setTextColor(ink)
            }
            tile.addView(add, FrameLayout.LayoutParams(-1, -1))
        } else {
            val image = image("查看" + label).apply {
                setOnClickListener {
                    val offset = formScroll?.scrollY ?: 0
                    showViewer(path, path) {
                        screen = Screen.FORM
                        renderForm(offset)
                    }
                }
            }
            tile.addView(image, FrameLayout.LayoutParams(-1, -1))
            thumbnail(image, path)
            if (slot != Slot.SCENE || draft.parent == null) {
                val change = photoAction(R.drawable.ic_photo_replace, "更换" + label) { pick(slot) }
                val remove = photoAction(R.drawable.ic_photo_remove, "移除" + label) { removePhoto(slot) }
                tile.addView(change, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.BOTTOM))
                tile.addView(remove, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.TOP))
            }
        }
        return tile
    }

    private fun photoAction(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = label
        scaleType = ImageView.ScaleType.CENTER
        setPadding(0, 0, 0, 0)
        background = InsetDrawable(RippleDrawable(blueRipple, outlined(surface, 16), null), dp(6))
        isEnabled = draft.uploading == null && !draft.submitting
        setOnClickListener { onClick() }
    }

    private fun removePhoto(slot: Slot) {
        when (slot) {
            Slot.SCENE -> {
                draft.scene = null
                draft.region = null
            }
            Slot.FABRIC -> draft.fabric = null
            Slot.SHEER -> draft.sheer = null
        }
        renderForm()
    }

    private fun pick(slot: Slot) {
        if (draft.uploading == null && !draft.submitting) {
            pickSlot = slot
            photoPicker.launch("image/*")
        }
    }

    private fun selectWindow(path: String) {
        val target = draft
        authenticated({ bitmap(it, path) }, { photo ->
            if (screen != Screen.FORM || draft !== target) return@authenticated
            val editor = WindowSelectionView(this, photo).apply {
                layoutParams = FrameLayout.LayoutParams(-1, dp(318))
                setBackgroundColor(ink)
                select(draft.region)
            }
            val container = FrameLayout(this).apply { addView(editor) }
            AlertDialog.Builder(this).setTitle("框选窗户").setView(container)
                .setNeutralButton("清除") { _, _ ->
                    draft.region = null
                    renderForm()
                }
                .setNegativeButton("取消", null)
                .setPositiveButton("应用") { _, _ ->
                    draft.region = editor.region
                    renderForm()
                }.show()
        })
    }

    private fun submit() {
        val target = draft
        if (target.submitting || target.uploading != null || target.scene == null) return
        target.submitting = true
        renderForm()
        val body = JSONObject().put("parentId", target.parent).put("sceneId", target.scene)
            .put("fabricId", target.fabric).put("sheerId", target.sheer)
            .put("ratio", OutputSize.outputRatio(target.ratio, target.direction))
            .put("resolution", target.resolution)
            .put("prompt", target.prompt).put("region", target.region?.json())
        authenticated({ repo.submit(it, body) }, { job ->
            target.submitting = false
            merge(listOf(job))
            persist()
            if (screen == Screen.FORM && draft === target) {
                detailId = job.id
                compare = false
                showDetail()
            } else if (screen == Screen.HISTORY) {
                renderHistory()
                refresh()
            }
        }, {
            target.submitting = false
            if (screen == Screen.FORM && draft === target) renderForm()
            notify(it)
        })
    }

    private fun scenePath(): String? {
        val parent = draft.parent
        return if (parent == null) draft.scene?.let(repo::asset) else "/jobs/" + parent + "/images/preview"
    }

    private fun selected() = jobs.firstOrNull { it.id == detailId }

    private fun showDetail(returning: Boolean = false) {
        val job = selected() ?: return showHistory()
        screen = Screen.DETAIL
        header("方案详情", ::showHistory, returning = returning)
        val (scroll, content) = column()
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(text(status(job), 23, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(text(if (job.model == "qwen") "千问" else "旧模型", 14, muted))
        content.addView(heading, spaced(8, 9))
        if (job.pending) content.addView(loadingBar(status(job)), spaced(10))
        val ratioLabel = ratios[job.ratio] ?: ratios.getValue("original")
        val directionLabel = directions[OutputSize.direction(job.ratio)]?.takeUnless { it == "跟随照片" }
        val sizeLabel = OutputSize.resolutionTier(job.resolution)
        val specs = listOfNotNull(ratioLabel, sizeLabel, directionLabel).joinToString("  ·  ")
        content.addView(text(date(job) + "  ·  " + specs, 14, muted), spaced(15))
        if (job.complete) {
            val tabs = LinearLayout(this)
            tabs.addView(button("现场照", compare) { compare = true; showDetail() }, weighted(7))
            tabs.addView(button("效果图", !compare) { compare = false; showDetail() }, weighted(0))
            content.addView(tabs, spaced(8))
        }
        val image = image("查看图片").apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(accentSurface)
        }
        val scene = repo.asset(job.sceneId)
        val small = if (job.complete && !compare) job.image("thumbnail") else scene
        val large = if (job.complete && !compare) job.image("preview") else scene
        thumbnail(image, small)
        image.setOnClickListener { showViewer(small, large) }
        content.addView(image, LinearLayout.LayoutParams(-1, dp(269)))
        job.error?.let { content.addView(text(it, 14, Color.rgb(149, 48, 38)), spaced(12, 10)) }
        if (job.complete) {
            val actions = LinearLayout(this)
            actions.addView(button("继续修改", true) { openForm(job) }, weighted(7))
            actions.addView(button("下载原图") { download(job, it) }, weighted(0))
            content.addView(actions, spaced(18, 13))
        } else if (!job.pending) {
            content.addView(button("修改后重试") { openForm(null, job) }, spaced(18, 13))
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun closeViewer() {
        val back = viewerReturn
        viewerReturn = null
        back?.invoke()
    }

    private fun showViewer(small: String, large: String, back: () -> Unit = { showDetail() }) {
        viewerReturn = back
        screen = Screen.VIEWER
        header("查看图片", ::closeViewer)
        val zoom = ZoomPhotoView(this).apply {
            setBackgroundColor(ink)
            contentDescription = "可放大和缩小的照片"
        }
        val spinner = loadingSpinner("正在加载图片")
        val viewer = FrameLayout(this).apply {
            addView(zoom, FrameLayout.LayoutParams(-1, -1))
            addView(spinner, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        }
        root.addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f))
        authenticated({ account ->
            if (small != large) {
                runCatching { bitmap(account, small) }.onSuccess { thumb ->
                    main.post {
                        if (zoom.isAttachedToWindow) {
                            zoom.show(thumb)
                            spinner.visibility = View.GONE
                        }
                    }
                }
            }
            bitmap(account, large)
        }, { photo ->
            if (zoom.isAttachedToWindow) {
                zoom.show(photo)
                spinner.visibility = View.GONE
            }
        }, {
            spinner.visibility = View.GONE
            notify(it)
        })
    }

    private fun download(job: Job, control: View) {
        downloadPhoto(job.image("original"), "窗帘效果图-" + job.id.take(8), control)
    }

    internal fun downloadChatImage(image: ChatImage, control: View) {
        downloadPhoto(image.path("original"), "对话图片-" + image.id.take(8), control)
    }

    internal fun downloadChatAttachment(attachment: ChatAttachment, control: View) {
        control.isEnabled = false
        authenticated({ account -> repo.image(account, attachment.download) }, { file ->
            control.isEnabled = true
            pendingDownload = file
            saveDocument.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = java.net.URLConnection.guessContentTypeFromName(attachment.name) ?: "application/octet-stream"
                putExtra(Intent.EXTRA_TITLE, attachment.name)
            })
        }, {
            control.isEnabled = true
            notify(it)
        })
    }

    internal fun previewChatImage(thumbnail: String, preview: String) {
        val zoom = ZoomPhotoView(this).apply {
            setBackgroundColor(ink)
            contentDescription = "可放大和缩小的照片"
        }
        val spinner = loadingSpinner("正在加载图片")
        val image = FrameLayout(this).apply {
            minimumHeight = resources.displayMetrics.heightPixels / 2
            addView(zoom, FrameLayout.LayoutParams(-1, -1))
            addView(spinner, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        }
        val dialog = AlertDialog.Builder(this).setTitle("查看图片").setView(image)
            .setPositiveButton("关闭", null).show()
        authenticated({ account ->
            runCatching { bitmap(account, thumbnail) }.onSuccess { thumb ->
                main.post {
                    if (dialog.isShowing) {
                        zoom.show(thumb)
                        spinner.visibility = View.GONE
                    }
                }
            }
            bitmap(account, preview)
        }, { photo ->
            if (dialog.isShowing) {
                zoom.show(photo)
                spinner.visibility = View.GONE
            }
        }, {
            spinner.visibility = View.GONE
            if (dialog.isShowing) notify(it)
        })
    }

    private fun downloadPhoto(path: String, name: String, control: View) {
        control.isEnabled = false
        authenticated({ account ->
            val file = repo.image(account, path)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            file to (options.outMimeType ?: "image/png")
        }, { (file, mime) ->
            control.isEnabled = true
            pendingDownload = file
            val suffix = if (mime == "image/jpeg") ".jpg" else ".png"
            saveDocument.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mime
                putExtra(Intent.EXTRA_TITLE, name + suffix)
            })
        }, {
            control.isEnabled = true
            notify(it)
        })
    }

    private fun date(job: Job) =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(job.createdAt))

    private fun status(job: Job) = when (job.status) {
        "QUEUED" -> "等待生成"
        "SUBMITTING", "RUNNING" -> "正在生成"
        "SAVING" -> "正在保存"
        "COMPLETED" -> "已完成"
        else -> "生成失败"
    }

    private fun bitmap(account: Session, path: String): Bitmap {
        val key = account.id + path
        bitmaps.get(key)?.let { return it }
        val file = repo.image(account, path)
        val bitmap = BitmapFactory.decodeFile(file.path) ?: throw IOException("无法打开图片")
        bitmaps.put(key, bitmap)
        return bitmap
    }

    internal fun thumbnail(view: ImageView, path: String, onReady: (Bitmap) -> Unit = {}) {
        view.tag = path
        view.setImageDrawable(null)
        val account = session ?: return
        bitmaps.get(account.id + path)?.let {
            onReady(it)
            view.setImageBitmap(it)
            return
        }
        authenticated({ bitmap(it, path) }, { photo ->
            if (view.tag == path) {
                onReady(photo)
                view.setImageBitmap(photo)
            }
        }, {})
    }

    private fun <T> authenticated(action: (Session) -> T, success: (T) -> Unit, failure: (String) -> Unit = ::notify) {
        val account = session ?: return
        work({ action(account) }, {
            if (session?.cookie == account.cookie) success(it)
        }, {
            if (session?.cookie == account.cookie) failure(it)
        }, { error ->
            if (error is ApiFailure && error.status == 401 && session?.cookie == account.cookie) {
                leave()
                showLogin("登录已失效，请重新登录")
                true
            } else false
        })
    }

    internal fun <T> chatWork(action: () -> T, success: (T) -> Unit, failure: (String) -> Unit) {
        authenticated({ action() }, success, failure)
    }

    internal fun disconnectChat(connection: HttpURLConnection) {
        if (!io.isShutdown) io.execute { connection.disconnect() }
    }

    private fun needsLocalNetwork(): Boolean {
        return Build.VERSION.SDK_INT >= 37 && repo.isLocalServer() &&
                checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
    }

    private fun allowLocalNetwork(callback: (Boolean) -> Unit) {
        if (needsLocalNetwork()) {
            onNetworkPermission = callback
            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            callback(true)
        }
    }

    private fun <T> work(action: () -> T, success: (T) -> Unit, failure: (String) -> Unit,
                         handled: (Throwable) -> Boolean = { false }) {
        io.execute {
            val result = runCatching(action)
            main.post {
                if (isDestroyed || isFinishing) return@post
                result.onSuccess(success).onFailure { error ->
                    if (!handled(error)) {
                        val message = when (error) {
                            is ApiFailure -> error.message ?: "操作失败，请重试"
                            is java.net.ConnectException, is java.net.SocketTimeoutException,
                            is java.net.UnknownHostException -> "无法连接服务，请检查网络"
                            else -> "操作失败，请重试"
                        }
                        failure(message)
                    }
                }
            }
        }
    }

    private fun header(
        title: String,
        back: (() -> Unit)? = null,
        action: String? = null,
        returning: Boolean = false,
        click: (View) -> Unit = {}
    ) {
        clearPage(returning)
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundColor(surface)
        }
        if (back != null) {
            bar.addView(button("返回") { back() }, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(10) })
        }
        bar.addView(text(title, 21, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (action != null) bar.addView(button(action, action = click))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(59)))
        root.addView(separator())
    }

    private fun clearPage(returning: Boolean = false) {
        if (renderedScreen == screen) {
            root.removeAllViews()
            return
        }
        val previous = renderedScreen
        val animate = previous != null && pageHost.isLaidOut && ValueAnimator.areAnimatorsEnabled()
        val showNavigation = screen == Screen.HOME || screen == Screen.ACCOUNT
        val switchTab = showNavigation && navigation.visibility == View.VISIBLE
        val incoming = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(paper)
        }
        pageSlide?.cancel()
        if (animate) {
            val backwards = returning || when (screen) {
                Screen.LOGIN -> true
                Screen.HOME -> previous != Screen.LOGIN
                Screen.HISTORY -> previous == Screen.DETAIL
                Screen.FORM -> previous == Screen.HISTORY || previous == Screen.VIEWER
                Screen.DETAIL -> previous == Screen.VIEWER
                else -> false
            }
            slidePage(root, incoming, backwards, if (switchTab) 230 else 270)
        } else {
            pageHost.removeAllViews()
            pageHost.addView(incoming, FrameLayout.LayoutParams(-1, -1))
        }
        bottomNavigation(showNavigation, animate && switchTab)
        renderedScreen = screen
        root = incoming
    }

    private fun slidePage(outgoing: View, incoming: View, backwards: Boolean, durationMs: Long) {
        val fromRight = backwards == (pageHost.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        val offset = if (fromRight) pageHost.width.toFloat() else -pageHost.width.toFloat()
        // 把退场页移到绘制层，保留画面但避免接收触摸。
        pageHost.overlay.add(outgoing)
        incoming.translationX = offset
        pageHost.addView(incoming, FrameLayout.LayoutParams(-1, -1))
        pageSlide = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(outgoing, View.TRANSLATION_X, 0f, -offset),
                ObjectAnimator.ofFloat(incoming, View.TRANSLATION_X, offset, 0f)
            )
            duration = durationMs
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pageHost.overlay.remove(outgoing)
                    incoming.translationX = 0f
                    pageSlide = null
                }
            })
        }
        pageSlide?.start()
    }

    private fun loadingBar(label: String) = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(primary)
        contentDescription = label
    }

    private fun loadingSpinner(label: String) = ProgressBar(this).apply {
        indeterminateTintList = ColorStateList.valueOf(primary)
        contentDescription = label
    }

    private fun bottomNavigation(visible: Boolean, animate: Boolean) {
        navigation.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            navigation.select(if (screen == Screen.HOME) 0 else 1, animate)
        } else {
            navigation.stopAnimation()
        }
    }

    private inner class BottomNavigation : LinearLayout(this@MainActivity) {
        private val tabs = listOf(
            navigationTab("工具", R.drawable.ic_nav_tools, ::showHome),
            navigationTab("我的", R.drawable.ic_nav_account, ::showAccount)
        )
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val indicatorColor = getColor(R.color.curtain_nav_indicator)
        private val ease = AccelerateDecelerateInterpolator()
        private var indicatorPosition = 0f
        private var indicatorScale = 1f
        private var animation: ValueAnimator? = null

        init {
            visibility = View.GONE
            setBackgroundColor(surface)
            setWillNotDraw(false)
            tabs.forEach { addView(it, weighted(0)) }
        }

        fun select(index: Int, animate: Boolean) {
            tabs.forEachIndexed { position, tab ->
                tab.isSelected = position == index
                val color = if (tab.isSelected) primary else muted
                tab.setTextColor(color)
                tab.compoundDrawablesRelative[1].setTint(color)
            }
            stopAnimation()
            if (!animate) {
                indicatorPosition = index.toFloat()
                indicatorScale = 1f
                invalidate()
                return
            }

            val startPosition = indicatorPosition
            val startScale = indicatorScale
            animation = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 210
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val progress = it.animatedFraction
                    // 先收缩，再移动，最后在目标图标下展开。
                    val movement = ease.getInterpolation(((progress - 0.23f) / 0.51f).coerceIn(0f, 1f))
                    indicatorPosition = startPosition + (index - startPosition) * movement
                    indicatorScale = if (progress < 0.23f) {
                        startScale + (0.34f - startScale) * ease.getInterpolation(progress / 0.23f)
                    } else {
                        0.34f + 0.66f * ease.getInterpolation(((progress - 0.74f) / 0.26f).coerceIn(0f, 1f))
                    }
                    invalidate()
                }
                start()
            }
        }

        fun stopAnimation() {
            animation?.cancel()
            animation = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = line
            canvas.drawRect(0f, 0f, width.toFloat(), dp(1).toFloat(), paint)
            val first = tabs[0]
            val second = tabs[1]
            val start = first.left + first.width / 2f
            val end = second.left + second.width / 2f
            val centerY = first.top + first.paddingTop + first.compoundDrawablesRelative[1].intrinsicHeight / 2f
            paint.color = indicatorColor
            canvas.drawCircle(start + (end - start) * indicatorPosition, centerY, dp(24) * indicatorScale, paint)
        }
    }

    private fun navigationTab(label: String, icon: Int, onSelect: () -> Unit) =
        button(label) { if (!it.isSelected) onSelect() }.apply {
            val drawable = getDrawable(icon)?.mutate()
            background = RippleDrawable(blueRipple, null, ColorDrawable(Color.WHITE))
            stateListAnimator = null
            elevation = 0f
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            minHeight = dp(70)
            setPadding(0, dp(14), 0, dp(6))
            textSize = 11f
            setTypeface(typeface, Typeface.NORMAL)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, drawable, null, null)
            compoundDrawablePadding = dp(12)
        }

    private fun column(): Pair<ScrollView, LinearLayout> {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(20))
            isFocusableInTouchMode = true
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        return scroll to content
    }

    internal fun choice(choices: Map<String, String>, current: String, label: String, onPick: (String) -> Unit): Button {
        var selected = current
        return button(choices.getValue(current) + "  ▾") { anchor ->
            val list = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            val popup = PopupWindow(list, anchor.width, -2, true).apply {
                setBackgroundDrawable(outlined(surface, 12))
                elevation = dp(8).toFloat()
                isOutsideTouchable = true
            }
            for ((value, title) in choices) {
                list.addView(text(title, 13, if (value == selected) primary else ink, value == selected).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(7), 0, dp(4), 0)
                    background = RippleDrawable(blueRipple,
                        outlined(if (value == selected) accentSurface else surface, 8, Color.TRANSPARENT), null)
                    isSelected = value == selected
                    setOnClickListener {
                        popup.dismiss()
                        selected = value
                        (anchor as Button).text = title + "  ▾"
                        anchor.contentDescription = label + "，" + title
                        onPick(value)
                    }
                }, LinearLayout.LayoutParams(-1, dp(42)))
            }
            popup.showAsDropDown(anchor, 0, dp(4))
        }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            contentDescription = label + "，" + choices.getValue(current)
        }
    }

    private fun image(description: String) = ImageView(this).apply {
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(accentSurface)
    }

    private fun passwordType() = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    private fun input(label: String, type: Int) = EditText(this).apply {
        inputType = type
        hint = label
        setTextColor(ink)
        setHintTextColor(muted)
        textSize = 16f
        minHeight = dp(48)
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = outlined(surface)
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, mainAction: Boolean = false, action: (View) -> Unit) = Button(this).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        setPadding(dp(12), 0, dp(12), 0)
        minHeight = dp(44)
        minimumHeight = dp(44)
        minWidth = 0
        minimumWidth = 0
        backgroundTintList = null
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        val normal = intArrayOf()
        val buttonBackground = StateListDrawable().apply {
            addState(disabled, outlined(if (mainAction) line else paper, 10))
            addState(normal, outlined(if (mainAction) primary else surface, 10, if (mainAction) primary else line))
        }
        val ripple = if (mainAction) ColorStateList.valueOf(0x26FFFFFF) else blueRipple
        background = RippleDrawable(ripple, buttonBackground, null)
        elevation = dp(if (mainAction) 2 else 1).toFloat()
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ColorStateList(arrayOf(disabled, normal), intArrayOf(muted, if (mainAction) surface else primary)))
        setOnClickListener(action)
    }

    private fun toolButton(label: String, icon: Int, action: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
        background = RippleDrawable(blueRipple, outlined(surface, 8), null)
        addView(ImageView(this@MainActivity).apply {
            setImageResource(icon)
            setColorFilter(primary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(6) })
        addView(text(label, 14, ink, true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-2, -2))
        contentDescription = label
        setOnClickListener { action() }
    }

    private fun separator() = View(this).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun outlined(fill: Int, radius: Int = 0, stroke: Int = line) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun spaced(bottom: Int, top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    private fun weighted(end: Int) = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(end) }

    private fun notify(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value + 0.5f).toInt()

    private enum class Screen { LOGIN, HOME, ACCOUNT, CHAT, HISTORY, FORM, DETAIL, VIEWER }

    private enum class Slot { SCENE, FABRIC, SHEER }

    private data class Draft(
        var parent: String? = null,
        val returnJobId: String? = null,
        var scene: String? = null,
        var fabric: String? = null,
        var sheer: String? = null,
        var ratio: String = "original",
        var direction: String = "source",
        var resolution: String = "1K",
        var prompt: String = "",
        var region: Region? = null,
        var uploading: Slot? = null,
        var submitting: Boolean = false
    )
}
