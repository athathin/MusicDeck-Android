package com.athathin.musicdeck.updates

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The app's releases on GitHub. Looking for a new version reads the project's normal release page: GitHub's API allows
 * only 60 requests an hour from one internet address, shared by every app and device on it. The API is asked once when there
 * is something new (notes, checksum), and when the page can't be read.
 */
class Releases(client: OkHttpClient, private val repo: String, private val app: String) {
    private val apkName = "$app.apk"
    private val http = client.newBuilder().followRedirects(false).build()

    /** The latest release; just its version when that is [current]. Throws [IOException] when GitHub can't be asked. */
    suspend fun latest(current: String): Release = withContext(Dispatchers.IO) {
        val tag = latestTag() ?: return@withContext api("latest") ?: throw IOException("there is no release on GitHub yet")
        val version = tag.removePrefix("v")
        if (version == current) return@withContext Release(version, "", null, null, 0, null)
        val details = try { api("tags/$tag") } catch (_: IOException) { null }
        details ?: Release(version, changelog(version).orEmpty(), null, "https://github.com/$repo/releases/download/$tag/$apkName", 0, null)
    }

    /** The release of [version] (its notes), null when there is none. Throws [IOException] when GitHub can't be asked. */
    suspend fun notesOf(version: String): Release? = withContext(Dispatchers.IO) {
        try { api("tags/v$version") }
        catch (e: IOException) { Release(version, changelog(version) ?: throw e, null, null, 0, null) }
    }

    /** The latest release's tag: github.com/…/releases/latest answers with the address of that release's page. */
    private fun latestTag(): String? = try {
        get("https://github.com/$repo/releases/latest").use { response ->
            val page = "https://github.com/$repo/releases/tag/"
            response.header("Location")?.takeIf { response.isRedirect && it.startsWith(page, ignoreCase = true) }
                ?.substring(page.length)?.takeIf { TAG.matches(it) }
        }
    } catch (_: IOException) { null }

    private fun api(what: String): Release? =
        get("https://api.github.com/repos/$repo/releases/$what", "application/vnd.github+json").use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw IOException(refusal(response))
            Updater.parse(response.body?.string().orEmpty(), apkName) ?: throw IOException("GitHub's answer couldn't be read")
        }

    /** [version]'s part of the project's CHANGELOG.md, which the release notes are made from. */
    private fun changelog(version: String): String? = try {
        get("https://raw.githubusercontent.com/$repo/main/CHANGELOG.md").use { if (it.isSuccessful) section(it.body?.string().orEmpty(), version) else null }
    } catch (_: IOException) { null }

    private fun get(url: String, accept: String = "*/*"): Response =
        http.newCall(Request.Builder().url(url).header("Accept", accept).header("User-Agent", "$app-Android").build()).execute()

    companion object {
        private val TAG = Regex("""v?\d[\w.\-]*""")

        fun section(changelog: String, version: String): String? =
            changelog.replace("\r\n", "\n").split(Regex("(?m)^## ")).drop(1)
                .firstOrNull { it.substringBefore('\n').trim().substringBefore(' ') == version }
                ?.substringAfter('\n', "")?.trim()?.takeIf { it.isNotEmpty() }

        /** Why GitHub said no, in words; the hourly limit with the time it ends. */
        private fun refusal(response: Response): String {
            val limited = response.code == 429 || response.code == 403 && response.header("x-ratelimit-remaining") == "0"
            if (!limited) return "GitHub answered ${response.code}"
            val until = response.header("x-ratelimit-reset")?.toLongOrNull()
                ?.let { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(it + 59)) }
            return "too many checks from this internet connection in the last hour. Try again " + (until?.let { "after $it" } ?: "later")
        }
    }
}
