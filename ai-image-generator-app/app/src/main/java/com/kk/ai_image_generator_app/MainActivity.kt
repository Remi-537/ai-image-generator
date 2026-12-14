package com.kk.ai_image_generator_app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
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
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private val ink = Color.rgb(37, 44, 39)
    private val muted = Color.rgb(92, 105, 94)
    private val paper = Color.rgb(244, 242, 236)
    private val surface = Color.rgb(255, 252, 247)
    private val line = Color.rgb(219, 217, 207)
    private val green = Color.rgb(49, 84, 66)
    private val ratios = linkedMapOf("original" to "沿用照片", "1:1" to "1:1", "4:3" to "4:3",
        "3:4" to "3:4", "16:9" to "16:9", "9:16" to "9:16")
    private val models = linkedMapOf("auto" to "自动", "wan" to "万相", "qwen" to "千问")
    private val repo by lazy { CurtainRepository(applicationContext) }
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private val cacheWriter = Executors.newSingleThreadExecutor()
    private val bitmaps = object : LruCache<String, Bitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private lateinit var root: LinearLayout
    private var session: Session? = null
    private var jobs = emptyList<Job>()
    private var screen = Screen.LOGIN
    private var detailId: String? = null
    private var compare = false
    private var draft = Draft()
    private var pickSlot: Slot? = null
    private var pendingDownload: File? = null
    private var syncing = false
    private var restoring = false
    private var more = false
    private var historyList: ListView? = null
    private var formScroll: ScrollView? = null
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
            }, { notify("原图已保存") }, ::notify)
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
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(paper)
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val padding = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
                or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (screen) {
                    Screen.VIEWER -> showDetail()
                    Screen.DETAIL -> showHistory()
                    Screen.FORM -> if (draft.parent == null) showHistory() else {
                        detailId = draft.parent
                        compare = false
                        showDetail()
                    }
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
        if (screen == Screen.HISTORY || screen == Screen.DETAIL) refresh()
    }

    override fun onStop() {
        main.removeCallbacks(heartbeat)
        super.onStop()
    }

    override fun onDestroy() {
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
        showHistory()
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
        session = null
        repo.saveSession(null)
        jobs = emptyList()
        bitmaps.evictAll()
        draft = Draft()
        compare = false
        detailId = null
        showLogin()
    }

    private fun showLogin(message: String = "") {
        screen = Screen.LOGIN
        root.removeAllViews()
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
                    work({ repo.login(user, secret) }, ::enter, {
                        error.text = it
                        control.isEnabled = true
                    })
                } else {
                    error.text = "未授权访问本地网络"
                    control.isEnabled = true
                }
            }
        }, spaced(16))
    }

    private fun showHistory() {
        screen = Screen.HISTORY
        renderHistory()
        refresh()
    }

    private fun renderHistory() {
        val old = historyList?.takeIf { it.isAttachedToWindow }
        val position = old?.firstVisiblePosition ?: 0
        val offset = old?.getChildAt(0)?.top ?: 0
        header("帘景", action = "账号", click = ::accountMenu)
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(15), dp(20), dp(12))
        }
        top.addView(text("历史方案", 23, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(button("新建效果图", true) { openForm(null) })
        root.addView(top)
        if (jobs.isEmpty()) {
            val empty = text(if (syncing || restoring) "正在同步方案…" else "暂无方案", 16, muted)
            empty.gravity = Gravity.CENTER
            root.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
            return
        }
        val list = ListView(this).apply {
            divider = null
            clipToPadding = false
            setPadding(dp(20), 0, dp(20), dp(14))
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
            setPadding(0, 0, 0, dp(8))
            val row = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = frame(surface)
                setPadding(dp(8), dp(7), dp(12), dp(7))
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

    private fun accountMenu(anchor: View) {
        val account = session ?: return
        PopupMenu(this, anchor).apply {
            menu.add(account.name).isEnabled = false
            menu.add("修改密码").setOnMenuItemClickListener {
                changePassword()
                true
            }
            menu.add("退出登录").setOnMenuItemClickListener {
                leave()
                work({ repo.logout(account) }, {}, {})
                true
            }
        }.show()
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
        draft = Draft(parent = retry?.parentId ?: parent?.id, scene = source?.sceneId,
            fabric = source?.fabricId, sheer = source?.sheerId, ratio = source?.ratio ?: "original",
            model = retry?.model ?: "auto", prompt = source?.prompt.orEmpty(), region = retry?.region)
        screen = Screen.FORM
        formScroll = null
        renderForm()
    }

    private fun renderForm() {
        val offset = formScroll?.takeIf { it.isAttachedToWindow }?.scrollY ?: 0
        header(if (draft.parent == null) "新建效果图" else "继续修改", { onBackPressedDispatcher.onBackPressed() })
        val (scroll, content) = column()
        val base = scenePath()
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
        content.addView(text("画幅", 16, ink, true), spaced(7))
        content.addView(choice(ratios, draft.ratio, "画幅") { draft.ratio = it }, spaced(13))
        content.addView(text("效果要求", 16, ink, true), spaced(7))
        val description = input("选填", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        description.minLines = 2
        description.maxLines = 6
        description.gravity = Gravity.TOP or Gravity.START
        description.filters = arrayOf(InputFilter.LengthFilter(600))
        description.setText(draft.prompt)
        description.doAfterTextChanged { draft.prompt = it?.toString().orEmpty() }
        content.addView(description, spaced(9))
        content.addView(button(if (draft.advanced) "高级设置  ▴" else "高级设置  ▾") {
            draft.advanced = !draft.advanced
            renderForm()
            if (draft.advanced) formScroll?.post { formScroll?.fullScroll(View.FOCUS_DOWN) }
        }, spaced(7))
        if (draft.advanced) {
            content.addView(text("生成模型", 15, ink, true), spaced(7))
            content.addView(choice(models, draft.model, "生成模型") { draft.model = it }, spaced(9))
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        formScroll = scroll
        if (offset > 0) scroll.post { scroll.scrollTo(0, offset) }
        val footer = LinearLayout(this).apply {
            setBackgroundColor(surface)
            setPadding(dp(20), dp(9), dp(20), dp(10))
        }
        val generate = button(if (draft.submitting) "正在提交…" else "生成效果图", true) { submit() }
        generate.isEnabled = !draft.submitting && draft.uploading == null && draft.scene != null
        footer.addView(generate, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(footer)
    }

    private fun material(slot: Slot, label: String, id: String?): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val title = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
            title.addView(text(label, 16, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
            if (id != null) {
                title.addView(button("移除") {
                    if (slot == Slot.FABRIC) draft.fabric = null else draft.sheer = null
                    renderForm()
                })
            }
            addView(title, LinearLayout.LayoutParams(-1, dp(44)))
            addView(photoTile(slot, id?.let(repo::asset), false))
        }
    }

    private fun photoTile(slot: Slot, path: String?, large: Boolean): View {
        val tile = FrameLayout(this).apply {
            background = frame(surface)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(if (large) 166 else 101))
        }
        val label = when (slot) {
            Slot.SCENE -> "现场照片"
            Slot.FABRIC -> "布帘"
            Slot.SHEER -> "纱帘"
        }
        if (path == null) {
            val caption = if (draft.uploading == slot) "正在上传…" else "＋ 添加" + label
            tile.addView(button(caption) { pick(slot) }, FrameLayout.LayoutParams(-1, -1))
        } else {
            val image = image(label)
            tile.addView(image, FrameLayout.LayoutParams(-1, -1))
            thumbnail(image, path)
            if (slot != Slot.SCENE || draft.parent == null) {
                val change = button(if (draft.uploading == slot) "上传中…" else "更换") { pick(slot) }
                change.contentDescription = "更换" + label
                tile.addView(change, FrameLayout.LayoutParams(-2, dp(44), Gravity.END or Gravity.BOTTOM).apply {
                    marginEnd = dp(7)
                    bottomMargin = dp(7)
                })
            }
        }
        return tile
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
                setBackgroundColor(Color.rgb(33, 38, 34))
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
            .put("fabricId", target.fabric).put("sheerId", target.sheer).put("ratio", target.ratio)
            .put("model", target.model).put("prompt", target.prompt).put("region", target.region?.json())
        authenticated({ repo.submit(it, body) }, { job ->
            target.submitting = false
            merge(listOf(job))
            persist()
            detailId = job.id
            compare = false
            showDetail()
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

    private fun showDetail() {
        val job = selected() ?: return showHistory()
        screen = Screen.DETAIL
        header("方案详情", ::showHistory)
        val (scroll, content) = column()
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(text(status(job), 23, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(text(models[job.model] ?: job.model, 14, muted))
        content.addView(heading, spaced(8, 9))
        content.addView(text(date(job) + "  ·  " + ratios[job.ratio].orEmpty(), 14, muted), spaced(15))
        if (job.complete) {
            val tabs = LinearLayout(this)
            tabs.addView(button("现场照", compare) { compare = true; showDetail() }, weighted(7))
            tabs.addView(button("效果图", !compare) { compare = false; showDetail() }, weighted(0))
            content.addView(tabs, spaced(8))
        }
        val image = image("查看图片").apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = frame(Color.rgb(233, 230, 221))
            clipToOutline = true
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

    private fun showViewer(small: String, large: String) {
        screen = Screen.VIEWER
        header("查看图片", ::showDetail)
        val zoom = ZoomPhotoView(this).apply {
            setBackgroundColor(Color.rgb(31, 35, 31))
            contentDescription = "可放大和缩小的照片"
        }
        root.addView(zoom, LinearLayout.LayoutParams(-1, 0, 1f))
        authenticated({ account ->
            if (small != large) {
                runCatching { bitmap(account, small) }.onSuccess { thumb ->
                    main.post { if (zoom.isAttachedToWindow) zoom.show(thumb) }
                }
            }
            bitmap(account, large)
        }, { photo ->
            if (zoom.isAttachedToWindow) zoom.show(photo)
        })
    }

    private fun download(job: Job, control: View) {
        control.isEnabled = false
        authenticated({ account ->
            val file = repo.image(account, job.image("original"))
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
                putExtra(Intent.EXTRA_TITLE, "窗帘效果图-" + job.id.take(8) + suffix)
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

    private fun thumbnail(view: ImageView, path: String) {
        view.tag = path
        view.setImageDrawable(null)
        val account = session ?: return
        bitmaps.get(account.id + path)?.let {
            view.setImageBitmap(it)
            return
        }
        authenticated({ bitmap(it, path) }, { photo ->
            if (view.tag == path) view.setImageBitmap(photo)
        }, {})
    }

    private fun <T> authenticated(action: (Session) -> T, success: (T) -> Unit, failure: (String) -> Unit = ::notify) {
        val account = session ?: return
        work({ action(account) }, {
            if (session?.token == account.token) success(it)
        }, {
            if (session?.token == account.token) failure(it)
        }, { error ->
            if (error is ApiFailure && error.status == 401 && session?.token == account.token) {
                leave()
                showLogin("登录已失效，请重新登录")
                true
            } else false
        })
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

    private fun header(title: String, back: (() -> Unit)? = null, action: String? = null, click: (View) -> Unit = {}) {
        root.removeAllViews()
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
        root.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(-1, dp(1)))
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

    private fun choice(choices: Map<String, String>, current: String, label: String, onPick: (String) -> Unit): View {
        return button(choices.getValue(current) + "  ▾") { anchor ->
            PopupMenu(this, anchor).apply {
                for ((value, title) in choices) {
                    menu.add(title).setOnMenuItemClickListener {
                        onPick(value)
                        (anchor as Button).text = title + "  ▾"
                        anchor.contentDescription = label + "，" + title
                        true
                    }
                }
            }.show()
        }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            contentDescription = label + "，" + choices.getValue(current)
        }
    }

    private fun image(description: String) = ImageView(this).apply {
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(Color.rgb(234, 231, 223))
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
        background = frame(surface)
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, primary: Boolean = false, action: (View) -> Unit) = Button(this).apply {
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
        val enabledBackground = frame(if (primary) green else surface, if (primary) green else line)
        val buttonBackground = StateListDrawable().apply {
            addState(disabled, frame(if (primary) Color.rgb(219, 228, 217) else paper))
            addState(normal, enabledBackground)
        }
        background = RippleDrawable(ColorStateList.valueOf(if (primary) 0x26FFFFFF else 0x19315442),
            buttonBackground, null)
        setTextColor(ColorStateList(arrayOf(disabled, normal), intArrayOf(muted, if (primary) surface else ink)))
        setOnClickListener(action)
    }

    private fun frame(fill: Int, stroke: Int = line) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(7).toFloat()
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

    private enum class Screen { LOGIN, HISTORY, FORM, DETAIL, VIEWER }

    private enum class Slot { SCENE, FABRIC, SHEER }

    private data class Draft(
        var parent: String? = null,
        var scene: String? = null,
        var fabric: String? = null,
        var sheer: String? = null,
        var model: String = "auto",
        var ratio: String = "original",
        var prompt: String = "",
        var advanced: Boolean = false,
        var region: Region? = null,
        var uploading: Slot? = null,
        var submitting: Boolean = false
    )
}
