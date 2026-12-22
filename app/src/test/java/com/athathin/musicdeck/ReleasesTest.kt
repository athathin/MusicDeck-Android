package com.athathin.musicdeck

import com.athathin.musicdeck.updates.Release
import com.athathin.musicdeck.updates.Releases
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Looking for updates against a made-up GitHub (nothing goes to the internet). */
class ReleasesTest {
    private val asked = mutableListOf<String>()
    private val page = "github.com/me/App-Android/releases/latest"
    private val limit = Answer(403, headers = mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "1766396779"))
    private val release = """{"tag_name":"v2.0","body":"New:\n- A","assets":[{"name":"App.apk","browser_download_url":"https://x/App.apk","size":5,"digest":"sha256:AB"}]}"""

    private class Answer(val code: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private fun to(address: String) = Answer(302, headers = mapOf("Location" to address))
    private val newest = to("https://github.com/me/App-Android/releases/tag/v2.0")

    /** GitHub with these answers by address (without https://); any other address has no connection. */
    private fun github(vararg answers: Pair<String, Answer>) = Releases(OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url.toString().removePrefix("https://").also { asked += it }
        val a = answers.toMap()[url] ?: throw IOException("no connection")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(a.code).message("-")
            .apply { a.headers.forEach { (k, v) -> header(k, v) } }.body(a.body.toResponseBody()).build()
    }.build(), "me/App-Android", "App")

    private fun Releases.find(current: String): Release = runBlocking { latest(current) }
    private fun Releases.failure(): String = try { find("1.0"); fail("should have failed"); "" } catch (e: IOException) { e.message.orEmpty() }

    @Test fun upToDateNeverAsksTheApi() {
        val found = github(page to newest).find("2.0")
        assertEquals("2.0", found.version)
        assertNull(found.apkUrl)
        assertEquals(listOf(page), asked)
    }

    @Test fun aNewVersionBringsItsNotesAndChecksum() {
        val found = github(page to newest, "$API/tags/v2.0" to Answer(200, release)).find("1.0")
        assertEquals("https://x/App.apk", found.apkUrl)
        assertEquals("AB", found.sha256)
    }

    @Test fun theUsedUpLimitDoesNotStopAnUpdate() {
        val found = github(page to newest, "$API/tags/v2.0" to limit, LOG to Answer(200, "# Changelog\n\n## 2.0 (1 Jan)\n\nNew:\n- B\n\n## 1.0\n\nold")).find("1.0")
        assertEquals("https://github.com/me/App-Android/releases/download/v2.0/App.apk", found.apkUrl)
        assertEquals("New:\n- B", found.notes)
        assertNull(found.sha256)
    }

    @Test fun anOddPageFallsBackToTheApi() {
        for (odd in listOf(to("https://evil.example/me/App-Android/releases/tag/v9"), to("https://github.com/me/App-Android/releases"),
            to("https://github.com/me/App-Android/releases/tag/../../x"), Answer(200, "hello"), Answer(500)))
            assertEquals("https://x/App.apk", github(page to odd, "$API/latest" to Answer(200, release)).find("1.0").apkUrl)
        assertEquals("2.0", github("$API/latest" to Answer(200, release)).find("1.0").version)
    }

    @Test fun whenNothingWorksItSaysWhy() {
        val limited = github("$API/latest" to limit).failure()
        assertTrue(limited, Regex("too many checks .* Try again after \\d\\d:\\d\\d").matches(limited))
        assertEquals("GitHub answered 403", github("$API/latest" to Answer(403)).failure())
        assertEquals("there is no release on GitHub yet", github("$API/latest" to Answer(404)).failure())
        assertEquals("no connection", github().failure())
    }

    @Test fun notesComeFromTheChangelogWhenTheApiSaysNo() = runBlocking {
        assertEquals("New:\n- C", github("$API/tags/v1.0" to limit, LOG to Answer(200, "x\r\n## 1.0.1\r\n\r\nno\r\n## 1.0\r\n\r\nNew:\r\n- C\r\n")).notesOf("1.0")?.notes)
        assertNull(github("$API/tags/v1.0" to Answer(404)).notesOf("1.0"))
        try { github("$API/tags/v1.0" to limit).notesOf("1.0"); fail("should have failed") } catch (_: IOException) { }
    }

    private companion object {
        const val API = "api.github.com/repos/me/App-Android/releases"
        const val LOG = "raw.githubusercontent.com/me/App-Android/main/CHANGELOG.md"
    }
}
