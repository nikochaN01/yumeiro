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
            val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("=")?.substringBefore("-")?.trim()?.toLongOrNull()
            val out = sock.getOutputStream()
            if (dropped && expireAfterDrop) {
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

    private fun metrics(engine: String, case: String, samples: List<Sample>, endStatus: String, file: File?) {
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
        log("UPD_METRIC engine=$engine case=$case firstByteMs=$firstByte updates=$updates maxGapMs=$maxGap maxJumpPct=${"%.1f".format(maxJump)} doneMs=$done end=$endStatus requests=${requests.get()} shaOk=${sha == expectedSha()}")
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
}
