/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Updater task: [ApkDownloader] against a real local HTTP server (a raw socket server, so a connection can be cut in
 * the middle of the body). Fail-before for each case: the system DownloadManager can't refresh an expired signed link
 * and has no Range-aware failover; these cases pin what the new engine must do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApkDownloaderTest {

    @get:Rule val tmp = TemporaryFolder()

    /** One request as the server saw it. */
    data class Req(val path: String, val range: String?)

    /** What to send: status, headers, body, and optionally cut the connection after [cutAfter] body bytes. */
    data class Reply(val code: Int, val headers: Map<String, String> = emptyMap(), val body: ByteArray = ByteArray(0), val cutAfter: Int = -1)

    private class Server(val handler: (Req, Int) -> Reply) : AutoCloseable {
        val socket = ServerSocket(0)
        val requests: MutableList<Req> = Collections.synchronizedList(mutableListOf())
        val base = "http://127.0.0.1:${socket.localPort}"
        private val t = thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { serve(c) }; runCatching { c.close() } }
            }
        }
        private fun serve(c: Socket) {
            val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val line = input.readLine() ?: return
            var range: String? = null
            while (true) {
                val h = input.readLine() ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Range:", true)) range = h.substringAfter(':').trim()
            }
            val req = Req(line.split(' ')[1], range)
            val n = synchronized(requests) { requests.add(req); requests.size }
            val r = handler(req, n)
            val out = c.getOutputStream()
            val head = StringBuilder("HTTP/1.1 ${r.code} X\r\n")
            val hs = r.headers.toMutableMap()
            hs.putIfAbsent("Content-Length", r.body.size.toString())
            hs["Connection"] = "close"
            hs.forEach { (k, v) -> head.append("$k: $v\r\n") }
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            if (r.cutAfter >= 0) { out.write(r.body, 0, r.cutAfter); out.flush(); c.shutdownOutput(); c.close(); return }
            out.write(r.body); out.flush()
        }
        override fun close() { socket.close() }
    }

    private val servers = mutableListOf<Server>()
    @After fun tearDown() { servers.forEach { it.close() } }
    private fun server(h: (Req, Int) -> Reply) = Server(h).also { servers += it }

    private val data = Random(7).nextBytes(300_000)
    private val sleeps = mutableListOf<Long>()

    private fun downloader(allowed: (String) -> Boolean = { true }) = ApkDownloader(
        open = { it.openConnection() as HttpURLConnection },
        hostAllowed = allowed,
        sleep = { sleeps += it },
        random = Random(1),
        readTimeoutMs = 5_000,
        connectTimeoutMs = 5_000,
    )

    /** Serves [data] with Range support (206 + Content-Range). */
    private fun ranged(req: Req, cutAfter: Int = -1): Reply {
        val from = req.range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
        return if (from == null) Reply(200, body = data, cutAfter = cutAfter)
        else Reply(206, mapOf("Content-Range" to "bytes $from-${data.size - 1}/${data.size}"), data.copyOfRange(from, data.size), cutAfter)
    }

    private fun target() = File(tmp.root, "u.apk")

    @Test fun steady_download_completes_with_progress_and_no_retry() {
        val s = server { r, _ -> ranged(r) }
        val progress = mutableListOf<ApkDownloader.Progress>()
        val f = downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) { progress += it }
        assertArrayEquals(data, f.readBytes())
        assertEquals(1, s.requests.size)
        assertEquals(data.size.toLong(), progress.last().downloaded)
        assertFalse(File(f.path + ".part").exists())
    }

    @Test fun dropped_connection_resumes_with_range_not_from_zero() {
        val s = server { r, n -> if (n == 1) ranged(r, cutAfter = 120_000) else ranged(r) }
        val f = downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
        assertArrayEquals(data, f.readBytes())
        assertEquals(2, s.requests.size)
        assertEquals("bytes=120000-", s.requests[1].range)
    }

    @Test fun expired_signed_link_is_asked_again_from_the_stable_url() {
        // /dl always redirects to a NEW signed link; a used signed link answers 403 (expired), like GitHub's.
        val used = mutableSetOf<String>()
        var issued = 0
        val s = server { r, _ ->
            when {
                r.path == "/dl" -> Reply(302, mapOf("Location" to "/signed/${++issued}"))
                r.path.startsWith("/signed/") && !used.add(r.path) -> Reply(403)
                r.path == "/signed/1" -> ranged(r, cutAfter = 50_000) // first link dies mid-file
                r.path == "/signed/2" -> Reply(403)                   // second one already expired
                else -> ranged(r)
            }
        }
        val f = downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
        assertArrayEquals(data, f.readBytes())
        assertEquals("every attempt starts at the stable URL", 3, s.requests.count { it.path == "/dl" })
        assertEquals("bytes=50000-", s.requests.last().range)
    }

    @Test fun retry_after_is_honoured_and_backoff_resets_after_progress() {
        val s = server { r, n ->
            when (n) {
                1 -> Reply(503, mapOf("Retry-After" to "7"))
                2 -> ranged(r, cutAfter = 10_000)
                else -> ranged(r)
            }
        }
        val f = downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
        assertArrayEquals(data, f.readBytes())
        assertEquals("Retry-After 7 s, in cancellable steps", 7_000L, sleeps.take(28).sum())
        assertTrue("after progress the wait is back to ≤1 s", sleeps.drop(28).sum() <= ApkDownloader.BACKOFF_START_MS * 2)
    }

    @Test fun moves_to_the_next_url_after_two_attempts_without_progress() {
        val bad = server { _, _ -> Reply(500) }
        val good = server { r, _ -> ranged(r) }
        val f = downloader().download(listOf("${bad.base}/dl", "${good.base}/dl"), target(), data.size.toLong(), { false }) {}
        assertArrayEquals(data, f.readBytes())
        assertEquals(2, bad.requests.size)
        assertEquals(1, good.requests.size)
    }

    @Test fun server_without_range_support_restarts_cleanly() {
        val s = server { _, n -> if (n == 1) Reply(200, body = data, cutAfter = 70_000) else Reply(200, body = data) }
        val f = downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
        assertArrayEquals("a 200 to a Range request overwrites, never appends", data, f.readBytes())
    }

    @Test fun cancel_stops_between_chunks_and_keeps_the_part_file() {
        val s = server { r, _ -> ranged(r) }
        var checks = 0
        try {
            downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { ++checks > 3 }) {}
            fail("not cancelled")
        } catch (_: CancellationException) { }
        assertFalse(target().exists())
        assertTrue(File(target().path + ".part").length() in 1 until data.size)
    }

    @Test fun redirect_to_a_host_that_is_not_allowed_is_refused() {
        val s = server { r, _ -> if (r.path == "/dl") Reply(302, mapOf("Location" to "/evil")) else ranged(r) }
        try {
            downloader(allowed = { !it.contains("/evil") }).download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
            fail("followed an untrusted redirect")
        } catch (e: ApkDownloader.DownloadFailedException) {
            assertTrue(e.message!!.contains("official"))
        }
        assertFalse(target().exists())
    }

    @Test fun gives_up_after_repeated_failures_without_progress() {
        val s = server { _, _ -> Reply(502) }
        try {
            downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
            fail("never gave up")
        } catch (_: ApkDownloader.DownloadFailedException) { }
        assertEquals(8, s.requests.size)
        assertTrue(sleeps.sum() <= 8 * ApkDownloader.BACKOFF_MAX_MS)
    }

    @Test fun a_complete_part_file_finishes_without_a_request() {
        val s = server { r, _ -> ranged(r) }
        File(target().path + ".part").writeBytes(data)
        val f = downloader().download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) {}
        assertArrayEquals(data, f.readBytes())
        assertEquals(0, s.requests.size)
    }

    @Test fun progress_is_throttled_to_about_200_ms() {
        var now = 0L
        val s = server { r, _ -> ranged(r) }
        val p = mutableListOf<ApkDownloader.Progress>()
        ApkDownloader(open = { it.openConnection() as HttpURLConnection }, hostAllowed = { true }, sleep = {},
            clock = { now += 10; now }).download(listOf("${s.base}/dl"), target(), data.size.toLong(), { false }) { p += it }
        // Every clock read advances 10 ms: at most one report per 200 ms of that clock, plus the first and the last.
        assertTrue("reports=${p.size} over ${now} ms", p.size <= now / 200 + 2)
        assertTrue(p.zipWithNext().all { (a, b) -> b.downloaded >= a.downloaded })
    }
}
