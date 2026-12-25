package com.deqin.inout.host.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

/** One private, non-backed-up installation identity. It is never exported to JS or sent with package downloads. */
object UpdateBridge {
    private val hashFormat = Regex("[a-f0-9]{64}")
    private const val APK = "APK"
    private const val WGT = "WGT"
    private const val MAX_PACKAGE = 256L * 1024 * 1024
    private val random = SecureRandom()
    private fun bytesHex(bytes: ByteArray): String {
        val chars = "0123456789abcdef"
        return buildString {
            bytes.forEach { append(chars[it.toInt() ushr 4 and 15]); append(chars[it.toInt() and 15]) }
        }
    }
    private fun randomHex() = bytesHex(ByteArray(32).also { random.nextBytes(it) })

    @Synchronized private fun identity(ctx: Context): JSONObject {
        val file = AtomicFile(File(ctx.noBackupFilesDir, "inout-install-v1"))
        if (file.baseFile.exists()) {
            val value = JSONObject(String(file.readFully(), Charsets.UTF_8))
            check(listOf("installId","secret").all { hashFormat.matches(value.getString(it)) })
            return value
        }
        val created = JSONObject().put("installId", randomHex()).put("secret", randomHex())
        val stream = file.startWrite()
        try {
            stream.write(created.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        return created
    }

    private fun open(url: String): HttpsURLConnection {
        val uri = URI(url)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null)
        return (uri.toURL().openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 5000
            readTimeout = 8000
            setRequestProperty("Accept-Encoding", "identity")
        }
    }

    private fun readSmall(source: InputStream): String = source.use { input ->
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            check(result.size() + count <= 256 * 1024)
            result.write(buffer, 0, count)
        }
        result.toString("UTF-8")
    }

    private fun request(ctx: Context, cmd: JSONObject): JSONObject {
        val action = cmd.getString("action")
        require(action in setOf("register","check","confirm","report"))
        val base = cmd.getString("baseUrl").trimEnd('/')
        require(URI(base).query == null)
        val body = cmd.getJSONObject("body")
        val id = identity(ctx)
        check(body.getString("installId") == id.getString("installId"))
        body.put("secret", id.getString("secret"))
        val data = body.toString().toByteArray()
        val conn = open("$base/inout/app-update/client/$action")
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.setFixedLengthStreamingMode(data.size)
            conn.outputStream.use { it.write(data) }
            check(conn.responseCode == 200)
            return JSONObject(readSmall(conn.inputStream))
        } finally { conn.disconnect() }
    }

    private fun verifiedManifest(ctx: Context, cmd: JSONObject): JSONObject {
        val content = cmd.getString("manifest")
        val pem = cmd.getString("publicKey").replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "").replace("\\n", "")
        verifyUpdateSignature(content, Base64.decode(pem, Base64.DEFAULT),
            Base64.decode(cmd.getString("signature"), Base64.DEFAULT))
        val manifest = JSONObject(content)
        check(manifest.getString("packageName") == ctx.packageName && ctx.packageName == "com.deqin.inout")
        check(manifest.getString("appId") == "__UNI__4275A0F")
        check(manifest.getString("packageType") in setOf(WGT, APK))
        check(hashFormat.matches(manifest.getString("sha256")))
        check(manifest.getLong("bytes") in 1..MAX_PACKAGE)
        return manifest
    }

    private fun directory(ctx: Context): File = File(ctx.noBackupFilesDir, "inout-packages").apply {
        check(isDirectory || mkdir())
    }
    internal fun packageFile(ctx: Context, hash: String, type: String): File {
        require(hashFormat.matches(hash) && type in setOf(APK, WGT))
        return File(directory(ctx), hash + "." + type.lowercase())
    }

    private fun digest(input: InputStream, size: Long, target: File? = null): String {
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        target?.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                check(total <= size)
                sha.update(buffer, 0, count)
                output?.write(buffer, 0, count)
            }
            output?.fd?.sync()
        }
        check(total == size)
        return bytesHex(sha.digest())
    }

    @Suppress("DEPRECATION")
    private fun inspectPackage(ctx: Context, file: File, meta: JSONObject) {
        if (meta.getString("packageType") == WGT) {
            ZipFile(file).use { zip ->
                var entries = 0
                var expanded = 0L
                val seen = hashSetOf<String>()
                for (entry in zip.entries()) {
                    val name = entry.name
                    require(!name.startsWith('/') && !name.contains('\\') && ".." !in name.split('/'))
                    require(entry.size >= 0 && seen.add(name))
                    expanded += entry.size
                    check(++entries <= 10000 && expanded <= MAX_PACKAGE)
                }
                check("app-service.js" in seen)
                val widget = JSONObject(readSmall(zip.getInputStream(zip.getEntry("manifest.json"))))
                check(widget.getString("id") == meta.getString("appId"))
                check(widget.getJSONObject("version").getInt("code") == meta.getInt("resourceCode"))
                check(widget.getJSONObject("version").getString("name") == meta.getString("versionName"))
            }
            return
        }
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val current = pm.getPackageInfo(ctx.packageName, flags)
        val incoming = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags))
        fun signers(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28)
            info.signingInfo?.apkContentsSigners?.toSet() else info.signatures?.toSet()
        val own = signers(current)
        check(!own.isNullOrEmpty() && own == signers(incoming))
        check(incoming.packageName == ctx.packageName && incoming.versionCode > current.versionCode)
        check(incoming.versionCode == meta.getInt("apkCode") && incoming.versionName == meta.getString("versionName"))
        check((incoming.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) <= Build.VERSION.SDK_INT)
    }

    @Synchronized private fun stage(ctx: Context, meta: JSONObject, url: String?): JSONObject {
        val hash = meta.getString("sha256")
        val file = packageFile(ctx, hash, meta.getString("packageType"))
        val expected = meta.getLong("bytes")
        if (file.exists() && (file.length() != expected || file.inputStream().use { digest(it, expected) } != hash)) {
            check(file.delete())
        }
        if (!file.exists()) {
            val conn = open(requireNotNull(url))
            val temp = File(file.parentFile, file.name + ".part")
            try {
                conn.readTimeout = 30000
                check(conn.responseCode == 200)
                check(conn.contentLengthLong < 0 || conn.contentLengthLong == expected)
                check(conn.inputStream.use { digest(it, expected, temp) } == hash)
                check(temp.renameTo(file))
            } finally {
                conn.disconnect()
                temp.delete()
            }
        }
        try { inspectPackage(ctx, file, meta) }
        catch (e: Exception) { file.delete(); throw e }
        // Only this dedicated directory belongs to the updater, never the application's business data.
        directory(ctx).listFiles()?.filter { it.name != file.name && it.isFile }?.forEach { it.delete() }
        return JSONObject().put("file", Uri.fromFile(file).toString())
            .put("canInstall", ctx.packageManager.canRequestPackageInstalls())
    }

    @Suppress("DEPRECATION")
    @JvmStatic fun run(ctx: Context, command: String): String {
        val cmd = JSONObject(command)
        return try {
            val result = when (cmd.getString("op")) {
                "info" -> {
                    val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                    JSONObject().put("installId", identity(ctx).getString("installId"))
                        .put("apkCode", info.versionCode).put("packageName", ctx.packageName)
                }
                "post" -> request(ctx, cmd)
                "signature" -> verifiedManifest(ctx, cmd)
                "stage" -> stage(ctx, verifiedManifest(ctx, cmd), if (cmd.has("url")) cmd.getString("url") else null)
                else -> error("Unsupported operation")
            }
            result.toString()
        } catch (_: Exception) {
            // Do not leak signed URLs, installation credentials, or server response bodies through bridge errors.
            JSONObject().put("failed", true).toString()
        }
    }

    @JvmStatic fun launch(activity: Activity, action: String, hash: String): String {
        return try {
            if (activity.isFinishing || activity.isDestroyed) return "FOREGROUND_REQUIRED"
            if (action == "settings") {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                return "SETTINGS"
            }
            require(action == "install")
            check(activity.packageManager.canRequestPackageInstalls())
            val file = packageFile(activity, hash, APK)
            check(file.isFile)
            val uri = Uri.Builder().scheme("content").authority(activity.packageName + ".inout-update").appendPath(file.name).build()
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, UpdatePackageProvider.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            "STARTED"
        } catch (_: Exception) { "UNAVAILABLE" }
    }
}
