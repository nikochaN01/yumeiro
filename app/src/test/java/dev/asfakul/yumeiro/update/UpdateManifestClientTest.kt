/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection

/** Updater task: the manifest the Worker serves, read the way the app reads it; plus the check cooldown/backoff. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UpdateManifestClientTest {

    private val o = UpdateConfig.owner
    private val r = UpdateConfig.repo
    private fun gh(tag: String, name: String) = "https://github.com/$o/$r/releases/download/$tag/$name"
    private fun api(id: Int) = "https://api.github.com/repos/$o/$r/releases/assets/$id"
    private val h = "a".repeat(64)

    /** Same shape as server/src/updates.ts buildManifest(). */
    private fun manifest(channel: String = "stable", mirror: String? = null, sha: String = h) = """
        {"schema":1,"channel":"$channel","generatedAt":"2026-12-09T00:00:00Z","source":"github","minSupportedVersionCode":0,
         "editions":{
          "phone":{"tag":"v2.7.0","versionName":"2.7.0","versionCode":27009000,"prerelease":false,"title":"Yumeiro v2.7.0",
            "notes":"Faster updates\n<!-- versionCode: 27009000 -->","publishedAt":"2026-12-09T00:00:00Z","htmlUrl":"https://github.com/$o/$r/releases/tag/v2.7.0",
            "assets":[
              {"name":"release-Yumeiro-v2.7.0.apk","abi":null,"size":40000000,"sha256":"$sha","urls":[${mirror?.let { "\"$it/v2.7.0/release-Yumeiro-v2.7.0.apk\"," } ?: ""}"${gh("v2.7.0", "release-Yumeiro-v2.7.0.apk")}"],"apiUrl":"${api(1)}"},
              {"name":"Yumeiro-v2.7.0-arm64-v8a.apk","abi":"arm64-v8a","size":20000000,"sha256":"$sha","urls":["${gh("v2.7.0", "Yumeiro-v2.7.0-arm64-v8a.apk")}"],"apiUrl":"${api(2)}"}
            ]},
          "tv":{"tag":"v2.7.0","versionName":"2.7.0","versionCode":27009000,"prerelease":false,"title":"Yumeiro v2.7.0","notes":"","publishedAt":"","htmlUrl":"",
            "assets":[{"name":"Yumeiro-TV-v2.7.0.tv.apk","abi":null,"size":41000000,"sha256":"$sha","urls":["${gh("v2.7.0", "Yumeiro-TV-v2.7.0.tv.apk")}"],"apiUrl":"${api(3)}"}]}
         }}
    """.trimIndent()

    @Test fun picks_the_device_abi_then_the_universal_file_and_the_tv_edition() {
        val arm = UpdateManifestClient.parseManifest(manifest(), "stable", tv = false, abis = listOf("arm64-v8a"))
        assertEquals("Yumeiro-v2.7.0-arm64-v8a.apk", arm.asset.name)
        assertEquals(27009000L, arm.versionCode)
        assertEquals("Faster updates", arm.notes)
        assertEquals(UpdateSource.MANIFEST, arm.source)
        assertEquals(2L, arm.asset.id)
        assertEquals("release-Yumeiro-v2.7.0.apk", UpdateManifestClient.parseManifest(manifest(), "stable", false, listOf("x86")).asset.name)
        assertEquals("Yumeiro-TV-v2.7.0.tv.apk", UpdateManifestClient.parseManifest(manifest(), "stable", true, listOf("arm64-v8a")).asset.name)
    }

    @Test fun mirror_urls_only_on_yumeiro_hosts_and_github_stays_the_fallback() {
        val ok = UpdateManifestClient.parseManifest(manifest(mirror = "https://dl.yumeiro.click"), "stable", false, emptyList())
        assertEquals(listOf("https://dl.yumeiro.click/v2.7.0/release-Yumeiro-v2.7.0.apk"), ok.asset.mirrorUrls)
        assertEquals(gh("v2.7.0", "release-Yumeiro-v2.7.0.apk"), ok.asset.browserUrl)
        val evil = UpdateManifestClient.parseManifest(manifest(mirror = "https://evil.example"), "stable", false, emptyList())
        assertTrue(evil.asset.mirrorUrls.isEmpty())
        val http = UpdateManifestClient.parseManifest(manifest(mirror = "http://dl.yumeiro.click"), "stable", false, emptyList())
        assertTrue(http.asset.mirrorUrls.isEmpty())
    }

    @Test fun refuses_wrong_channel_unknown_schema_bad_hash_and_foreign_files() {
        fun bad(json: String, channel: String = "stable") = runCatching { UpdateManifestClient.parseManifest(json, channel, false, emptyList()) }.isFailure
        assertTrue("a Beta manifest is never read as Stable", bad(manifest(channel = "beta")))
        assertTrue(bad(manifest().replace("\"schema\":1", "\"schema\":2")))
        assertTrue(bad(manifest(sha = "nothex")))
        assertTrue(bad(manifest().replace("https://github.com/$o/$r/", "https://github.com/someone/else/")))
    }

    @Test fun release_codec_keeps_mirrors_and_reads_old_saved_downloads() {
        val r = UpdateManifestClient.parseManifest(manifest(mirror = "https://dl.yumeiro.click"), "stable", false, emptyList())
        val back = ReleaseCodec.decode(ReleaseCodec.encode(r))!!
        assertEquals(r, back)
        val old = ReleaseCodec.encode(r).replace(Regex(""","mirrors":\[[^\]]*\]"""), "").replace("MANIFEST", "PUBLIC")
        assertEquals(emptyList<String>(), ReleaseCodec.decode(old)!!.asset.mirrorUrls)
        assertEquals("an unknown source name falls back", UpdateSource.PUBLIC, ReleaseCodec.decode(ReleaseCodec.encode(r).replace("MANIFEST", "FUTURE"))!!.source)
    }

    // ---------------------------------------------------------------- HTTP: ETag, 304, 429, fallback signal

    private lateinit var server: MockWebServer
    private val store = HashMap<String, Pair<String, String>>()
    private val cache = object : UpdateManifestClient.Cache {
        override fun get(channel: String) = store[channel]
        override fun put(channel: String, etag: String, body: String) { store[channel] = etag to body }
    }

    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { runCatching { server.close() } }

    private fun client() = UpdateManifestClient(cache, base = server.url("/v1/updates").toString().trimEnd('/'),
        open = { it.openConnection() as HttpURLConnection })

    @Test fun sends_if_none_match_and_uses_the_cached_copy_on_304() {
        server.enqueue(MockResponse.Builder().addHeader("ETag", "\"e1\"").body(manifest()).build())
        server.enqueue(MockResponse.Builder().code(304).build())
        assertEquals("v2.7.0", client().fetch("stable", false, emptyList()).tagName)
        assertNull(server.takeRequest().headers["If-None-Match"])
        assertEquals("v2.7.0", client().fetch("stable", false, emptyList()).tagName)
        assertEquals("\"e1\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test fun our_429_is_not_a_reason_to_go_to_github_but_errors_are() {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "90").build())
        try { client().fetch("stable", false, emptyList()); fail() } catch (e: UpdateManifestClient.RateLimited) { assertEquals(90_000L, e.retryAfterMs) }
        server.enqueue(MockResponse.Builder().code(503).build())
        try { client().fetch("stable", false, emptyList()); fail() } catch (_: UpdateManifestClient.Unavailable) { }
        server.enqueue(MockResponse.Builder().body("{not json").build())
        try { client().fetch("stable", false, emptyList()); fail() } catch (_: UpdateManifestClient.Unavailable) { }
    }

    // ---------------------------------------------------------------- cooldown and backoff

    @Test fun automatic_checks_wait_six_hours_and_respect_the_backoff() {
        val h6 = UpdateConfig.AUTO_CHECK_INTERVAL_MS
        val t = 10 * h6
        assertTrue("never checked", UpdateManager.autoCheckDue(t, 0, 0))
        assertTrue(!UpdateManager.autoCheckDue(t, t - h6 + 1000, 0))
        assertTrue(UpdateManager.autoCheckDue(t, t - h6, 0))
        assertTrue("clock moved back: check", UpdateManager.autoCheckDue(t, t + 5000, 0))
        assertTrue("backoff wins", !UpdateManager.autoCheckDue(t, 0, t + 1))
        assertEquals(15 * 60_000L, UpdateManager.backoffMs(1, 0.5))
        assertEquals(30 * 60_000L, UpdateManager.backoffMs(2, 0.5))
        assertEquals("capped at 6 h", h6, UpdateManager.backoffMs(9, 0.5))
        assertTrue(UpdateManager.backoffMs(1, 0.0) == 12 * 60_000L && UpdateManager.backoffMs(1, 1.0) == 18 * 60_000L)
    }
}
