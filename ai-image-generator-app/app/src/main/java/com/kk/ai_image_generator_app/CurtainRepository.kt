package com.kk.ai_image_generator_app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.InetAddresses
import android.net.Uri
import android.os.Build
import android.util.AtomicFile

import androidx.annotation.RequiresApi

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpCookie
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

import org.json.JSONArray
import org.json.JSONObject

internal data class Session(val cookie: String, val id: String, val name: String) {
    fun json() = JSONObject().put("cookie", cookie).put("id", id).put("name", name)

    companion object {
        fun read(value: JSONObject): Session? {
            val cookie = value.optString("cookie").takeIf { it.isNotBlank() } ?: return null
            return Session(cookie, value.getString("id"), value.getString("name"))
        }
    }
}

internal data class Region(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun json() = JSONObject().put("left", left).put("top", top).put("right", right).put("bottom", bottom)
}

internal data class Job(val json: JSONObject) {
    val id: String get() = json.getString("id")
    val parentId: String? get() = optional("parentId")
    val sceneId: String get() = json.getString("sceneId")
    val fabricId: String? get() = optional("fabricId")
    val sheerId: String? get() = optional("sheerId")
    val model: String get() = json.getString("model")
    val ratio: String get() = json.getString("ratio")
    val resolution: String get() = json.optString("resolution", "standard")
    val prompt: String get() = json.optString("prompt")
    val status: String get() = json.getString("status")
    val error: String? get() = optional("error")
    val createdAt: Long get() = json.getLong("createdAt")
    val region: Region? get() = json.optJSONObject("region")?.let {
        Region(it.getDouble("left"), it.getDouble("top"), it.getDouble("right"), it.getDouble("bottom"))
    }
    val complete: Boolean get() = status == "COMPLETED"
    val pending: Boolean get() = status in setOf("QUEUED", "SUBMITTING", "RUNNING", "SAVING")

    fun image(variant: String) = "/jobs/" + id + "/images/" + variant

    private fun optional(key: String) = if (json.isNull(key)) null else json.getString(key)
}

internal class ApiFailure(val status: Int, message: String) : IOException(message)

internal class CurtainRepository(private val context: Context) {
    private val preferences = context.getSharedPreferences("curtain", Context.MODE_PRIVATE)
    private val url = BuildConfig.CURTAIN_API_URL.trimEnd('/') + "/api"

    @RequiresApi(29)
    fun isLocalServer(): Boolean {
        val host = URI.create(url).host.orEmpty().lowercase().trim('[', ']')
        if (!InetAddresses.isNumericAddress(host)) return host.endsWith(".local")
        val address = InetAddresses.parseNumericAddress(host)
        val uniqueLocal = ':' in host && address.address[0].toInt() and 0xfe == 0xfc
        return address.isSiteLocalAddress || address.isLinkLocalAddress || uniqueLocal
    }

    fun session(): Session? {
        val stored = preferences.getString("session", null) ?: return null
        return Session.read(JSONObject(stored)) ?: run {
            saveSession(null)
            null
        }
    }

    fun saveSession(session: Session?) {
        preferences.edit().putString("session", session?.json()?.toString()).apply()
    }

    fun login(username: String, password: String): Session {
        val body = JSONObject().put("username", username).put("password", password)
        return jsonRequest("/session", null, body) { connection ->
            val cookie = connection.headerFields.entries
                .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { header -> header.value.flatMap(HttpCookie::parse) }
                .firstOrNull { it.name == "satoken" && it.value.isNotBlank() && !it.hasExpired() }
                ?: throw IOException("未收到登录会话，请重新登录")
            val profile = JSONObject(readText(connection)).getJSONObject("employee")
            Session("${cookie.name}=${cookie.value}", profile.getString("id"), profile.getString("displayName"))
        }
    }

    fun logout(session: Session) {
        text("/session/logout", session, JSONObject())
    }

    fun changePassword(session: Session, current: String, password: String) {
        text("/session/password", session, JSONObject().put("current", current).put("password", password))
    }

    fun history(session: Session, before: String? = null): List<Job> {
        val path = if (before == null) "/jobs" else "/jobs?before=" + before
        return jobs(JSONArray(text(path, session)))
    }

    fun detail(session: Session, id: String) = Job(JSONObject(text("/jobs/" + id, session)))

    fun submit(session: Session, body: JSONObject) = Job(JSONObject(text("/jobs", session, body)))

    fun readHistory(session: Session): List<Job> {
        val file = historyFile(session)
        return if (file.baseFile.exists()) jobs(JSONArray(file.readFully().toString(Charsets.UTF_8))) else emptyList()
    }

    fun saveHistory(session: Session, jobs: List<Job>) {
        val file = historyFile(session)
        val output = file.startWrite()
        try {
            output.write(JSONArray(jobs.map { it.json }).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
    }

    fun image(session: Session, path: String): File {
        val directory = File(context.cacheDir, "images/" + session.id)
        val destination = File(directory, path.trimStart('/').replace('/', '_'))
        if (destination.exists()) return destination
        directory.mkdirs()
        val temporary = File.createTempFile("image-", ".part", directory)
        try {
            request(path, session) { connection ->
                connection.inputStream.use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output) }
                }
            }
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
        return destination
    }

    fun asset(id: String) = "/assets/" + id

    fun upload(session: Session, uri: Uri): String {
        val picture = readPhoto(uri)
        val bytes = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.JPEG, 94, bytes)
        picture.recycle()
        val boundary = "curtain-" + UUID.randomUUID()
        val start = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; " +
            "filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray()
        val end = ("\r\n--" + boundary + "--\r\n").toByteArray()
        return request("/assets", session, "POST", {
            setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary)
            setFixedLengthStreamingMode(start.size + bytes.size() + end.size)
            outputStream.use { stream ->
                stream.write(start)
                bytes.writeTo(stream)
                stream.write(end)
            }
        }) { connection ->
            JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).getString("id")
        }
    }

    private fun readPhoto(uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val scale = minOf(1.0, 2048.0 / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(
                    maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt())
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0) throw IOException("无法读取选中的照片")
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 4096) {
            options.inSampleSize *= 2
        }
        val orientation = context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
        val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("无法读取选中的照片")
        val rotate = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90f
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270f
            else -> 0f
        }
        val scale = minOf(1f, 2048f / maxOf(bitmap.width, bitmap.height))
        val mirror = orientation in setOf(
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE
        )
        val matrix = Matrix().apply {
            postScale(if (mirror) -scale else scale, scale)
            postRotate(rotate)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    private fun text(path: String, session: Session?, body: JSONObject? = null): String =
        jsonRequest(path, session, body, read = ::readText)

    private fun readText(connection: HttpURLConnection): String =
        if (connection.responseCode == 204) "" else connection.inputStream.bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    internal fun <T> jsonRequest(
        path: String,
        session: Session?,
        body: JSONObject?,
        method: String = if (body == null) "GET" else "POST",
        read: (HttpURLConnection) -> T
    ): T {
        return request(path, session, method, {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                setRequestProperty("Content-Type", "application/json")
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }
        }, read)
    }

    internal fun <T> request(
        path: String,
        session: Session?,
        method: String = "GET",
        prepare: HttpURLConnection.() -> Unit = {},
        read: (HttpURLConnection) -> T
    ): T {
        val connection = URL(url + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = false
            connection.doOutput = method == "POST" || method == "PUT"
            connection.useCaches = false
            if (session != null) connection.setRequestProperty("Cookie", session.cookie)
            connection.prepare()
            val status = connection.responseCode
            if (status !in 200..299) {
                val text = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                val message = runCatching { JSONObject(text ?: "").optString("message") }.getOrNull()
                throw ApiFailure(status, message?.takeIf { it.isNotBlank() } ?: "服务请求失败")
            }
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun historyFile(session: Session) = AtomicFile(File(context.filesDir, "history-" + session.id + ".json"))

    private fun jobs(array: JSONArray) = List(array.length()) { Job(array.getJSONObject(it)) }
}
