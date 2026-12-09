/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Updater task: the same file, the same throttled local server, measured through each download engine.
 *
 * The server sends [SIZE] bytes at [RATE] bytes/s, honours `Range`, and can (a) drop the connection once at 40 %, and
 * (b) answer 403 to every later request for that path (a GitHub signed link that has expired). Every 100 ms the test
 * records the bytes the engine reports, then logs one `UPD_METRIC` line: time to the first byte reported, number of
 * progress updates, the longest gap between two updates, the largest jump in percent, the time to finish, and the end.
 */
@RunWith(AndroidJUnit4::class)
class UpdaterDownloadDeviceTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun log(s: String) = Log.i("YuUpdater", s)
    private lateinit var server: ServerSocket
    private val requests = AtomicInteger(0)
    @Volatile private var dropOnceAt = -1L
    @Volatile private var expireAfterDrop = false
    @Volatile private var dropped = false
    private val signed = AtomicInteger(0)
    private val issuedBeforeDrop: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    companion object {
        const val SIZE = 12L * 1024 * 1024
        const val RATE = 600L * 1024
        fun byteAt(i: Long): Byte = ((i * 31) xor (i ushr 9)).toByte()
        fun expectedSha(): String {
            val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024); var i = 0L
            while (i < SIZE) { val n = minOf(buf.size.toLong(), SIZE - i).toInt(); for (k in 0 until n) buf[k] = byteAt(i + k); md.update(buf, 0, n); i += n }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    @Before fun setUp() {
        server = ServerSocket(0)
        thread(isDaemon = true, name = "upd-test-server") {
            while (!server.isClosed) { val s = runCatching { server.accept() }.getOrNull() ?: break; thread(isDaemon = true) { serve(s) } }
        }
    }

    @After fun tearDown() { runCatching { server.close() } }

    private fun serve(s: Socket) = runCatching {
        s.use { sock ->
            val input = sock.getInputStream().bufferedReader()
            val lines = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            requests.incrementAndGet()
            val path = lines.firstOrNull()?.split(' ')?.getOrNull(1).orEmpty()
            if (path == "/stable") {
                // Like github.com/.../releases/download/…: a redirect to a NEW signed link every time.
                val link = "/signed/${signed.incrementAndGet()}"
                if (!dropped) issuedBeforeDrop += link
                sock.getOutputStream().apply { write("HTTP/1.1 302 Found\r\nLocation: $link\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                return@use
            }
            val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("=")?.substringBefore("-")?.trim()?.toLongOrNull()
            val out = sock.getOutputStream()
            // After the drop, the link handed out before it has expired (the DownloadManager case uses one link only).
            if (dropped && expireAfterDrop && (path == "/apk" || path in issuedBeforeDrop)) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return@use
            }
            val start = range ?: 0L
            val head = if (range != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-${SIZE - 1}/$SIZE\r\n" else "HTTP/1.1 200 OK\r\n"
            out.write((head + "Content-Type: application/vnd.android.package-archive\r\nAccept-Ranges: bytes\r\nContent-Length: ${SIZE - start}\r\nConnection: close\r\n\r\n").toByteArray())
            val chunk = 16 * 1024; val buf = ByteArray(chunk); var i = start
            val t0 = SystemClock.elapsedRealtime()
            while (i < SIZE) {
                if (!dropped && dropOnceAt in 1..i) { dropped = true; sock.close(); return@use }
                val n = minOf(chunk.toLong(), SIZE - i).toInt()
                for (k in 0 until n) buf[k] = byteAt(i + k)
                out.write(buf, 0, n); i += n
                val due = (i - start) * 1000 / RATE
                val waited = SystemClock.elapsedRealtime() - t0
                if (due > waited) Thread.sleep(due - waited)
            }
            out.flush()
        }
    }

    private data class Sample(val t: Long, val bytes: Long, val total: Long, val status: Int)

    private data class Result(val firstByte: Long, val updates: Int, val maxGap: Long, val maxJump: Double, val done: Long, val end: String, val shaOk: Boolean)

    private fun metrics(engine: String, case: String, samples: List<Sample>, endStatus: String, file: File?): Result {
        val t0 = samples.firstOrNull()?.t ?: 0L
        val firstByte = samples.firstOrNull { it.bytes > 0 }?.let { it.t - t0 } ?: -1
        var updates = 0; var maxGap = 0L; var maxJump = 0.0; var last: Sample? = null
        for (s in samples) {
            val l = last
            if (l == null || s.bytes != l.bytes) {
                if (l != null) { updates++; maxGap = maxOf(maxGap, s.t - l.t); maxJump = maxOf(maxJump, (s.bytes - l.bytes) * 100.0 / SIZE) }
                last = s
            }
        }
        val done = samples.lastOrNull()?.let { it.t - t0 } ?: -1
        val sha = file?.takeIf { it.exists() }?.let { f -> MessageDigest.getInstance("SHA-256").also { md -> f.inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } } }.digest().joinToString("") { "%02x".format(it) } }
        val r = Result(firstByte, updates, maxGap, maxJump, done, endStatus, sha == expectedSha())
        log("UPD_METRIC engine=$engine case=$case firstByteMs=$firstByte updates=$updates maxGapMs=$maxGap maxJumpPct=${"%.1f".format(maxJump)} doneMs=$done end=$endStatus requests=${requests.get()} shaOk=${r.shaOk}")
        return r
    }

    /** The current engine: Android's DownloadManager, polled like UpdateManager.pollDownload (read every 100 ms here). */
    private fun runDownloadManager(case: String, limitMs: Long) {
        val dm = ctx.getSystemService(DownloadManager::class.java)
        val name = "upd-$case-${System.nanoTime()}.apk"
        val req = DownloadManager.Request(Uri.parse("http://127.0.0.1:${server.localPort}/apk"))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
            .setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, "updates-test/$name")
        val id = dm.enqueue(req)
        val samples = ArrayList<Sample>()
        val end = SystemClock.elapsedRealtime() + limitMs
        var status = "TIMEOUT"
        while (SystemClock.elapsedRealtime() < end) {
            dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (c.moveToFirst()) {
                    val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    samples += Sample(SystemClock.elapsedRealtime(), c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)), c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)), st)
                    if (st == DownloadManager.STATUS_SUCCESSFUL) status = "SUCCESS"
                    if (st == DownloadManager.STATUS_FAILED) status = "FAILED(reason=${c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))})"
                }
            }
            if (status != "TIMEOUT") break
            Thread.sleep(100)
        }
        val file = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "updates-test/$name")
        metrics("downloadmanager", case, samples, status, file)
        dm.remove(id)
    }

    @Test fun dm_a_steadyLink() = runDownloadManager("steady", 60_000)

    @Test fun dm_b_dropAt40() { dropOnceAt = SIZE * 4 / 10; runDownloadManager("drop40", 90_000) }

    @Test fun dm_c_dropThenLinkExpired() { dropOnceAt = SIZE * 4 / 10; expireAfterDrop = true; runDownloadManager("expired", 90_000) }

    /** The new engine (UpdateManager → UpdateDownloadWorker → ApkDownloader), on the stable URL that redirects. */
    private fun runStream(case: String): Result {
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "updates-test").apply { mkdirs() }
        val target = File(dir, "stream-$case-${System.nanoTime()}.apk")
        val samples = java.util.Collections.synchronizedList(ArrayList<Sample>())
        samples += Sample(SystemClock.elapsedRealtime(), 0, SIZE, 0)
        val dl = dev.asfakul.yumeiro.update.ApkDownloader(hostAllowed = { it.startsWith("http://127.0.0.1:${server.localPort}/") })
        val status = try {
            dl.download(listOf("http://127.0.0.1:${server.localPort}/stable"), target, SIZE, isCancelled = { false }) { p ->
                samples += Sample(SystemClock.elapsedRealtime(), p.downloaded, p.total, 0)
            }
            "SUCCESS"
        } catch (t: Throwable) { "FAILED(${t.javaClass.simpleName}: ${t.message})" }
        val r = metrics("stream", case, samples.toList(), status, target)
        target.delete()
        return r
    }

    @Test fun st_a_steadyLink() {
        val r = runStream("steady")
        org.junit.Assert.assertEquals("SUCCESS", r.end); org.junit.Assert.assertTrue(r.shaOk)
        org.junit.Assert.assertTrue("progress gap ${r.maxGap} ms", r.maxGap <= 600)
        org.junit.Assert.assertTrue("progress jump ${r.maxJump} %", r.maxJump <= 2.0)
    }

    @Test fun st_b_dropAt40() {
        dropOnceAt = SIZE * 4 / 10
        val r = runStream("drop40")
        org.junit.Assert.assertEquals("SUCCESS", r.end); org.junit.Assert.assertTrue(r.shaOk)
        org.junit.Assert.assertTrue("resumed, did not start over: ${r.done} ms", r.done < 30_000)
    }

    @Test fun st_c_dropThenLinkExpired() {
        dropOnceAt = SIZE * 4 / 10; expireAfterDrop = true
        val r = runStream("expired")
        org.junit.Assert.assertEquals("SUCCESS", r.end); org.junit.Assert.assertTrue(r.shaOk)
        org.junit.Assert.assertTrue("a fresh link was asked for", signed.get() >= 2)
    }
}
