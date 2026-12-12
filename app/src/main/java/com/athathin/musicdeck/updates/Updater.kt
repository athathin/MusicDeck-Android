package com.athathin.musicdeck.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A release on GitHub: its version (the tag without "v"), notes, date ("Dec 13, 2026") and APK (null: it has none). */
data class Release(val version: String, val notes: String, val date: String?, val apkUrl: String?, val size: Long, val sha256: String?)

/**
 * The app updating itself from github.com/athathin/<App>-Android, like the PC Deck apps: the latest release is installed
 * whenever its version differs from this one (up or down). The APK is checked first: this app, a newer build number
 * (Android won't install a lower one), and signed with the same key as the app installed now.
 */
class Updater(private val context: Context, val app: String) {
    val repo = "athathin/$app-Android"
    val apkName = "$app.apk"
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val folder get() = File(context.cacheDir, "update")

    /** This app's version, without a "-beta" kind of ending. */
    val current: String
        get() = (context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0").substringBefore('-')

    /** The latest release. Throws [IOException] when GitHub can't be reached. */
    suspend fun latest(): Release = get("https://api.github.com/repos/$repo/releases/latest")
        ?: throw IOException("There is no release on GitHub yet")

    /** The release of [version] (its notes), null when there is none. */
    suspend fun notesOf(version: String): Release? = runCatching { get("https://api.github.com/repos/$repo/releases/tags/v$version") }.getOrNull()

    fun isUpdate(release: Release) = release.apkUrl != null && release.version != current

    private suspend fun get(url: String): Release? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "$app-Android")   // (GitHub wants one; nothing about the user)
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext null
            if (!response.isSuccessful) throw IOException("GitHub answered ${response.code}")
            parse(response.body?.string().orEmpty(), apkName)
        }
    }

    /** Downloads the release's APK (progress 0..1 as it goes) and checks it. Returns the checked file. */
    suspend fun download(release: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val url = release.apkUrl ?: throw IOException("The release has no $apkName")
        folder.deleteRecursively()
        folder.mkdirs()
        val file = File(folder, "$app-${release.version}.apk")

        val request = Request.Builder().url(url).header("User-Agent", "$app-Android").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The download failed (${response.code})")
            val body = response.body ?: throw IOException("The download was empty")
            val total = body.contentLength().takeIf { it > 0 } ?: release.size
            val digest = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        if (total > 0) progress((done.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256 != null && !hash.equals(release.sha256, ignoreCase = true)) {
                file.delete()
                throw IOException("The download is damaged (its checksum doesn't match). Try again.")
            }
        }
        check(file)
        file
    }

    private fun check(file: File) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(file.path, flags) ?: fail(file, "The download isn't an app Android can read.")
        val mine = pm.getPackageInfo(context.packageName, flags)
        if (apk.packageName != context.packageName) fail(file, "The download is another app (${apk.packageName}).")
        if (versionCode(apk) <= versionCode(mine)) fail(file, "The download has an older build number than the $app you have, so Android won't install it.")
        if (signatures(apk) != signatures(mine)) fail(file, "The download isn't signed like your $app, so it wasn't installed.")
    }

    private fun fail(file: File, message: String): Nothing {
        file.delete()
        throw IOException(message)
    }

    /** Whether Android lets this app install apps ("Install unknown apps"). */
    fun mayInstall() = context.packageManager.canRequestPackageInstalls()

    /** Opens Android's "Install unknown apps" screen for this app. */
    fun askToInstall() = context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** Hands the APK to Android's installer (which may ask to confirm). False when the app may not install apps yet. */
    fun install(file: File): Boolean {
        if (!mayInstall()) { askToInstall(); return false }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite(apkName, 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResult::class.java)
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0   // (Android adds the result to it)
            val callback = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
            session.commit(callback.intentSender)
        }
        return true
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val dateFormat = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)

        fun parse(text: String, apkName: String): Release? = runCatching {
            val root = json.parseToJsonElement(text).jsonObject
            val tag = root.string("tag_name") ?: return null
            val asset = root["assets"]?.jsonArray?.map { it.jsonObject }?.firstOrNull { it.string("name") == apkName }
            Release(
                version = tag.removePrefix("v").removePrefix("V"),
                notes = root.string("body").orEmpty().trim(),
                date = root.string("published_at")?.let { runCatching { OffsetDateTime.parse(it).format(dateFormat) }.getOrNull() },
                apkUrl = asset?.string("browser_download_url"),
                size = asset?.get("size")?.jsonPrimitive?.longOrNull ?: 0,
                sha256 = asset?.string("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
            )
        }.getOrNull()

        private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull

        @Suppress("DEPRECATION")
        private fun versionCode(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

        @Suppress("DEPRECATION")
        private fun signatures(info: PackageInfo): Set<String> {
            val sigs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
            return sigs.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
        }
    }
}

/** Android's installer reporting back: asks the user to confirm when it needs to, and keeps a failure to show. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                              else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updates.failed(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.failed("The update was cancelled.")
            else -> Updates.failed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android couldn't install the update.")
        }
    }
}
