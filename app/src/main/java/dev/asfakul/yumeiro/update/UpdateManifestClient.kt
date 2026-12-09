/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import dev.asfakul.yumeiro.BuildConfig
import dev.asfakul.yumeiro.network.readAtMost
import dev.asfakul.yumeiro.security.TrustedSources
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updater task: reads Yumeiro's cached update manifest (`https://api.yumeiro.click/v1/updates/{stable,beta}.json`)
 * instead of calling the GitHub API from every app. The Worker builds it from the same GitHub releases (one GitHub call
 * serves every install), so the files, hashes and version codes are the ones GitHub publishes. The manifest is sent
 * with If-None-Match; an unchanged one costs a 304 with no body.
 *
 * Any failure except our own "slow down" (429) throws [Unavailable]; [UpdateManager] then asks GitHub directly, as
 * before, so the manifest can never be the reason an update is missed.
 */
internal class UpdateManifestClient(
    private val cache: Cache,
    private val base: String = "https://${BuildConfig.CLOUD_HOST}/v1/updates",
    private val open: (URL) -> HttpURLConnection = { dev.asfakul.yumeiro.network.AppProxy.open(it) as HttpURLConnection },
) {
    /** ETag + body of the last manifest per channel (kept in [UpdatePreferences]). */
    interface Cache {
        fun get(channel: String): Pair<String, String>?
        fun put(channel: String, etag: String, body: String)
    }

    /** The manifest can't be used right now: ask GitHub instead. */
    class Unavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** Our own service asked to slow down: don't fall back to GitHub (that would move the load there). */
    class RateLimited(val retryAfterMs: Long) : IOException("Too many update checks right now. Please try again in a few minutes.")

    fun fetch(channel: String, tv: Boolean, abis: List<String>): ReleaseInfo {
        val body = fetchBody(channel)
        return try {
            parseManifest(body, channel, tv, abis)
        } catch (t: Throwable) {
            throw Unavailable("manifest unusable: ${t.message}", t)
        }
    }

    private fun fetchBody(channel: String): String {
        val cached = cache.get(channel)
        val conn = try {
            open(URL("$base/$channel.json")).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Yumeiro/${BuildConfig.VERSION_NAME} (Android)")
                if (cached != null) setRequestProperty("If-None-Match", cached.first)
            }
        } catch (t: Throwable) { throw Unavailable("manifest connect", t) }
        try {
            val code = try { conn.responseCode } catch (t: Throwable) { throw Unavailable("manifest unreachable", t) }
            when (code) {
                304 -> return cached?.second ?: throw Unavailable("304 without a cached copy")
                200 -> {
                    val bytes = conn.inputStream.use { it.readAtMost(MAX_BYTES + 1) }
                    if (bytes.size > MAX_BYTES) throw Unavailable("manifest too large")
                    val text = bytes.decodeToString()
                    conn.getHeaderField("ETag")?.takeIf { it.isNotBlank() }?.let { cache.put(channel, it, text) }
                    return text
                }
                429 -> throw RateLimited(retryAfterMs(conn.getHeaderField("Retry-After")))
                else -> throw Unavailable("manifest HTTP $code")
            }
        } catch (e: IOException) {
            throw if (e is RateLimited || e is Unavailable) e else Unavailable("manifest read", e)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MS = 10_000
        private const val MAX_BYTES = 256 * 1024
        private const val SCHEMA = 1
        private val SHA256_HEX = Regex("^[0-9a-f]{64}$")
        private val VERSION_CODE_MARKER = Regex("""<!--\s*versionCode:\s*(\d+)\s*-->""")

        fun retryAfterMs(header: String?): Long =
            (header?.trim()?.toLongOrNull()?.coerceIn(1, 3600) ?: 300L) * 1000L

        /**
         * The release this device should get from a manifest: the edition (phone or TV), then the file for the
         * device's preferred processor, else the universal file (`release-…` first), else any processor file — the
         * same order as [GitHubReleaseClient.parseRelease]. Every file must be on the official GitHub repository with
         * a SHA-256; mirror URLs are kept only on Yumeiro's own mirror hosts. Exposed for unit tests.
         */
        fun parseManifest(
            json: String, channel: String, tv: Boolean, abis: List<String>,
            owner: String = UpdateConfig.owner, repo: String = UpdateConfig.repo,
        ): ReleaseInfo {
            val m = JSONObject(json)
            if (m.optInt("schema") != SCHEMA) throw IOException("unknown manifest schema ${m.optInt("schema")}")
            if (m.optString("channel") != channel) throw IOException("manifest is for another channel")
            val e = m.optJSONObject("editions")?.optJSONObject(if (tv) "tv" else "phone")
                ?: throw IOException("no ${if (tv) "TV" else "phone"} release in the manifest")
            val list = e.optJSONArray("assets") ?: throw IOException("no files")
            val byAbi = HashMap<String, JSONObject>()
            var universal: JSONObject? = null
            for (i in 0 until list.length()) {
                val a = list.optJSONObject(i) ?: continue
                val name = a.optString("name")
                // Same rules as the GitHub path: the right edition, never bridge or old-Beta-app files.
                if (!name.endsWith(".apk", true) || GitHubReleaseClient.isTvAsset(name) != tv || !GitHubReleaseClient.assetFits(name, bridge = false)) continue
                val abi = a.optString("abi").takeIf { it.isNotBlank() && it != "null" }
                if (abi != null) byAbi.putIfAbsent(abi, a)
                else if (universal == null || name.startsWith("release-", true)) universal = a
            }
            val apk = abis.firstNotNullOfOrNull { byAbi[it] } ?: universal ?: byAbi.values.firstOrNull()
                ?: throw IOException("no installable file")
            val urls = apk.optJSONArray("urls")?.let { u -> List(u.length()) { u.optString(it) } }.orEmpty()
            val github = urls.lastOrNull { TrustedSources.isOfficialReleaseAssetUrl(it, owner, repo) }
                ?: throw IOException("no official GitHub URL")
            val api = apk.optString("apiUrl").takeIf { TrustedSources.isOfficialReleaseAssetUrl(it, owner, repo) }.orEmpty()
            val mirrors = urls.filter { it != github && UpdateConfig.isTrustedMirror(it) }
            val sha = apk.optString("sha256").lowercase().takeIf { SHA256_HEX.matches(it) }
                ?: throw IOException("no SHA-256")
            val tag = e.optString("tag").ifBlank { throw IOException("no tag") }
            val notes = e.optString("notes")
            val code = e.optLong("versionCode", -1L).takeIf { it > 0 }
                ?: VERSION_CODE_MARKER.find(notes)?.groupValues?.get(1)?.toLongOrNull()
            return ReleaseInfo(
                tagName = tag,
                versionName = e.optString("versionName").ifBlank { tag.removePrefix("beta-").removePrefix("v").removePrefix("V") },
                versionCode = code,
                title = e.optString("title").ifBlank { tag },
                notes = notes.replace(VERSION_CODE_MARKER, "").trim(),
                publishedAt = e.optString("publishedAt"),
                htmlUrl = e.optString("htmlUrl"),
                asset = ApkAsset(
                    id = api.substringAfterLast('/').toLongOrNull() ?: 0L,
                    name = apk.optString("name"),
                    sizeBytes = apk.optLong("size"),
                    apiUrl = api,
                    browserUrl = github,
                    sha256 = sha,
                    checksumsUrl = null,
                    mirrorUrls = mirrors,
                ),
                source = UpdateSource.MANIFEST,
            )
        }
    }
}
