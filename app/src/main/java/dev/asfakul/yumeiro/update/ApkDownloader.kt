/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import kotlin.random.Random

/**
 * Updater task: Yumeiro's own resumable APK download (replaces the system DownloadManager for new downloads).
 *
 * Why: GitHub hands out a signed file link that expires about an hour after it is issued, and the system
 * DownloadManager can't ask for a new one; it also reports progress only when polled. Here every attempt asks the
 * stable release URL again (GitHub redirects to a fresh signed link), resumes the `.part` file with `Range`, waits as
 * long as `Retry-After` says, backs off with jitter (reset as soon as bytes arrive again), moves to the next URL after
 * two attempts with no progress, and reports progress at most every [progressEveryMs] with a smoothed speed and ETA.
 *
 * The finished file is not trusted here: [UpdateManager] checks its SHA-256 and signing certificate as before.
 */
internal class ApkDownloader(
    private val open: (URL) -> HttpURLConnection = { dev.asfakul.yumeiro.network.AppProxy.open(it) as HttpURLConnection },
    /** Every URL, also after redirects, must pass this (GitHub download hosts or a Yumeiro mirror). */
    private val hostAllowed: (String) -> Boolean,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val progressEveryMs: Long = 200L,
    /** Attempts in a row without one new byte before the download gives up (the `.part` file stays for a retry). */
    private val maxStalledAttempts: Int = 8,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
) {
    data class Progress(val downloaded: Long, val total: Long, val bytesPerSecond: Long, val etaMs: Long, val attempt: Int)

    class DownloadFailedException(message: String, cause: Throwable? = null) : IOException(message, cause)

    private class HttpStatus(val code: Int, val retryAfterMs: Long?) : IOException("HTTP $code")

    /** Total requests made (all attempts, all URLs): for the device benchmark. */
    @Volatile var requests: Int = 0
        private set

    /**
     * Downloads to [target] (via `[target].part`) and returns it. [expectedSize] (> 0) is checked and lets a complete
     * `.part` finish without a request. [isCancelled] is checked between chunks and while waiting.
     */
    fun download(
        urls: List<String>,
        target: File,
        expectedSize: Long,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
    ): File {
        require(urls.isNotEmpty()) { "no download URL" }
        val part = File(target.path + ".part")
        target.parentFile?.mkdirs()
        var urlIndex = 0
        var stalled = 0           // attempts in a row with no new byte
        var stalledOnUrl = 0      // same, for the current URL
        var backoffMs = BACKOFF_START_MS
        var attempt = 0
        var lastError: Throwable? = null
        var meter = Meter(clock())
        while (true) {
            if (isCancelled()) throw CancellationException("cancelled")
            val have = part.length()
            if (expectedSize > 0 && have == expectedSize) return finish(part, target)
            if (expectedSize > 0 && have > expectedSize) part.delete()
            attempt++
            val before = part.length()
            var waitMs: Long? = null
            try {
                fetchOnce(urls[urlIndex], part, expectedSize, isCancelled) { downloaded, total ->
                    meter.sample(clock(), downloaded)?.let { (speed, eta) ->
                        onProgress(Progress(downloaded, total, speed, eta(total), attempt))
                    }
                }
                val got = part.length()
                if (expectedSize <= 0 || got == expectedSize) {
                    onProgress(Progress(got, if (expectedSize > 0) expectedSize else got, meter.speed, 0, attempt))
                    return finish(part, target)
                }
                lastError = DownloadFailedException("The download ended early.")
            } catch (c: CancellationException) {
                throw c
            } catch (s: HttpStatus) {
                lastError = s
                when (s.code) {
                    416 -> part.delete()                                 // our offset is wrong: start over
                    429, 503 -> waitMs = s.retryAfterMs
                    in 400..499 -> if (s.code !in setOf(403, 404, 408, 410)) throw DownloadFailedException(
                        "The download was refused (HTTP ${s.code}).", s)  // 403/404/410: expired link → ask again
                }
                if (s.retryAfterMs != null) waitMs = s.retryAfterMs
            } catch (e: SecurityException) {
                throw DownloadFailedException(e.message ?: "Update stopped: the download didn't come from the official Yumeiro release.", e)
            } catch (e: IOException) {
                lastError = e                                            // dropped connection, timeout, DNS, …
            }
            if (isCancelled()) throw CancellationException("cancelled")
            if (part.length() > before) {
                stalled = 0; stalledOnUrl = 0; backoffMs = BACKOFF_START_MS // progress: start the backoff again
            } else {
                stalled++; stalledOnUrl++
                if (stalled >= maxStalledAttempts) throw DownloadFailedException(
                    "The download keeps failing. Check your connection and try again.", lastError)
                if (stalledOnUrl >= 2 && urls.size > 1) { urlIndex = (urlIndex + 1) % urls.size; stalledOnUrl = 0 }
            }
            val pause = waitMs ?: (backoffMs / 2 + random.nextLong(backoffMs / 2 + 1)) // jitter: 50–100 %
            backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
            sleepCancellable(pause.coerceAtMost(RETRY_AFTER_MAX_MS), isCancelled)
            meter = Meter(clock())
        }
    }

    private fun finish(part: File, target: File): File {
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true); part.delete()
        }
        return target
    }

    private fun sleepCancellable(ms: Long, isCancelled: () -> Boolean) {
        var left = ms
        while (left > 0) {
            if (isCancelled()) throw CancellationException("cancelled")
            val step = left.coerceAtMost(250)
            sleep(step); left -= step
        }
    }

    private fun fetchOnce(url: String, part: File, expectedSize: Long, isCancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        if (!hostAllowed(url)) throw SecurityException("Update stopped: the download link isn't from the official Yumeiro release.")
        val have = part.length()
        requests++
        val conn = open(URL(url)).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", "Yumeiro/${dev.asfakul.yumeiro.BuildConfig.VERSION_NAME} (Android)")
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        try {
            val code = conn.responseCode
            if (!hostAllowed(conn.url.toString())) throw SecurityException("Update stopped: the download didn't come from the official Yumeiro release.")
            val append = when (code) {
                206 -> {
                    val start = CONTENT_RANGE.find(conn.getHeaderField("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull()
                    if (start != have) { part.delete(); throw IOException("The server resumed at the wrong place.") }
                    true
                }
                200 -> false                                            // no resume support here: start over
                else -> throw HttpStatus(code, conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.times(1000))
            }
            val length = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            val total = when {
                expectedSize > 0 -> expectedSize
                length >= 0 -> (if (append) have else 0L) + length
                else -> -1L
            }
            var done = if (append) have else 0L
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(BUFFER)
                    progress(done, total)
                    while (true) {
                        if (isCancelled()) throw CancellationException("cancelled")
                        val n = try { input.read(buf) } catch (e: InterruptedIOException) { throw IOException("read timed out", e) }
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (expectedSize in 1 until done) throw IOException("The file is larger than the release says.")
                        progress(done, total)
                    }
                    out.flush(); out.fd.sync()
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Speed (bytes/s, smoothed) and ETA from progress samples, at most every [progressEveryMs]. */
    private inner class Meter(private var lastAt: Long) {
        private var lastBytes = -1L
        var speed = 0L
            private set
        fun sample(now: Long, bytes: Long): Pair<Long, (Long) -> Long>? {
            if (lastBytes < 0) { lastBytes = bytes; lastAt = now; return speed to ::eta } // first: at once
            val dt = now - lastAt
            if (dt < progressEveryMs) return null
            val inst = (bytes - lastBytes).coerceAtLeast(0) * 1000 / dt
            speed = if (speed == 0L) inst else (inst * 3 + speed * 7) / 10 // EWMA, α = 0.3
            lastBytes = bytes; lastAt = now
            return speed to ::eta
        }
        fun eta(total: Long): Long = if (speed > 0 && total > 0) ((total - lastBytes).coerceAtLeast(0) * 1000 / speed) else -1
    }

    companion object {
        private const val BUFFER = 64 * 1024
        const val BACKOFF_START_MS = 1_000L
        const val BACKOFF_MAX_MS = 30_000L
        private const val RETRY_AFTER_MAX_MS = 120_000L
        private val CONTENT_RANGE = Regex("""bytes\s+(\d+)-""")
    }
}
