/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.graphics.Bitmap
import android.opengl.GLES20
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.Player
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.DefaultGlObjectsProvider
import androidx.media3.effect.GlShaderProgram
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.player.FrameBlend
import dev.asfakul.yumeiro.player.PictureLook
import dev.asfakul.yumeiro.stream.StreamMediaFactory
import dev.asfakul.yumeiro.ui.motion.FluidMotion
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.random.Random

/**
 * r42 (owner, 21:50): "smooth motion is not working properly". Measured on the emulator's GPU with the real pass:
 *
 * - a: a textured square moves 5 px between two real frames; the in-between frame (30 → 60 fps) must show it about
 *   half way (its centre within 1 px of +2.5 px) and once (no wider than the square plus 2 px: no double image).
 *   r41 kept the nearest real frame wherever something moved, so the square stayed at 0 or +5.
 * - b: playing a clip with Motion smoothing 60 fps, the pass keeps up in real time (as many real frames a second as
 *   Off renders, never buffering) and hands on one in-between frame per real frame.
 *
 * Log tag YuMotion42; GR42_MOTION lines are the evidence.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class GroupR42MotionDeviceTest {
    companion object { @JvmStatic @org.junit.BeforeClass fun grantFirst() = FirstRun.grant() }
    @get:Rule val hang = HangDumpRule()
    @get:Rule val scenario = ActivityScenarioRule(MainActivity::class.java)
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private var player: ExoPlayer? = null
    private fun log(s: String) = Log.w("YuMotion42", s)
    private fun <T> main(block: () -> T): T { val r = AtomicReference<T>(); inst.runOnMainSync { r.set(block()) }; return r.get() }

    @Before fun setUp() { PictureLook.init(ctx); PictureLook.resetAll(ctx) }
    @After fun tearDown() { main { player?.release() }; PictureLook.resetAll(ctx); PictureLook.resetForTests(); FluidMotion.setVideoTarget(null) }

    private val w = 320; private val h = 184; private val side = 40; private val y0 = 72
    private val noise = Random(42).let { r -> IntArray(side * side) { 40 + r.nextInt(200) } }

    /** Mid-grey with a [side]-px square of fixed noise whose left edge is at [x]. */
    private fun frame(x: Int): Bitmap {
        val px = IntArray(w * h) { 0xFF808080.toInt() }
        for (j in 0 until side) for (i in 0 until side) {
            val v = noise[j * side + i]; px[(y0 + j) * w + x + i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** The square's centre and width in [rgba] (columns that differ from the grey). */
    private fun square(rgba: ByteArray): Pair<Double, Int> {
        var sum = 0.0; var n = 0.0; var cols = 0
        for (x in 0 until w) {
            var e = 0.0
            for (y in y0 until y0 + side) e += abs((rgba[(y * w + x) * 4].toInt() and 255) - 128)
            if (e / side > 12) { cols++; sum += x * e; n += e }
        }
        return (if (n > 0) sum / n else -1.0) to cols
    }

    @Test fun a_inBetweenFrameFollowsTheMotion() {
        val display = GlUtil.getDefaultEglDisplay()
        val egl = GlUtil.createEglContext(display)
        val surface = GlUtil.createFocusedPlaceholderEglSurface(egl, display)
        try {
            val provider: GlObjectsProvider = DefaultGlObjectsProvider(egl)
            val program = FrameBlend(60f, maxFactor = 5, strength = 1f).toGlShaderProgram(ctx, false)
            val shots = ArrayList<Pair<Long, ByteArray>>()
            program.setOutputListener(object : GlShaderProgram.OutputListener {
                override fun onOutputFrameAvailable(outputTexture: GlTextureInfo, presentationTimeUs: Long) {
                    GlUtil.focusFramebufferUsingCurrentContext(outputTexture.fboId, w, h)
                    val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
                    GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                    val b = ByteArray(w * h * 4); buf.get(b)
                    // glReadPixels starts at the bottom row; the frames were uploaded top row first.
                    val flipped = ByteArray(b.size)
                    for (y in 0 until h) System.arraycopy(b, y * w * 4, flipped, (h - 1 - y) * w * 4, w * 4)
                    shots += presentationTimeUs to flipped
                    program.releaseOutputFrame(outputTexture)
                }
            })
            program.setInputListener(object : GlShaderProgram.InputListener {})
            val x0 = 100; val step = 5
            val texA = GlUtil.createTexture(frame(x0)); val texB = GlUtil.createTexture(frame(x0 + step))
            program.queueInputFrame(provider, provider.createBuffersForTexture(texA, w, h), 0L)
            program.queueInputFrame(provider, provider.createBuffersForTexture(texB, w, h), 33_333L)
            GLES20.glFinish()
            log("GR42_MOTION frames=${shots.map { it.first }}")
            assertTrue("one in-between frame between the two real ones: ${shots.map { it.first }}", shots.size == 3)
            val (c0, _) = square(shots[0].second)
            val (cm, wm) = square(shots[1].second)
            val (c1, _) = square(shots[2].second)
            val want = (c0 + c1) / 2
            log("GR42_MOTION real0=${"%.2f".format(c0)} mid=${"%.2f".format(cm)} (want ${"%.2f".format(want)}) width=$wm real1=${"%.2f".format(c1)}")
            assertTrue("the real frames are the input ($c0, $c1)", abs(c1 - c0 - step) < 0.6)
            assertTrue("the in-between frame shows the square half way: ${"%.2f".format(cm)} vs ${"%.2f".format(want)}", abs(cm - want) <= 1.0)
            assertTrue("one square, not a double image: $wm columns for a $side px square", wm <= side + 2)
            program.release()
        } finally {
            GlUtil.destroyEglSurface(display, surface)
            GlUtil.destroyEglContext(display, egl)
        }
    }

    @Test fun b_inBetweenFramesReachTheScreen() {
        val f = File(ctx.cacheDir, "motion42_clip.mp4")
        inst.context.assets.open("clarity_mid_clip.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
        val uri = android.net.Uri.fromFile(f).toString()
        val title = "Motion test · S1E1"
        PictureLook.setTitle(PictureLook.titleKey(title))
        PictureLook.save(ctx, PictureLook.Profile(interp = PictureLook.Interp.OFF), false, null)
        val rendered = AtomicInteger(0)
        val first = CountDownLatch(1)
        val p = main {
            val pl = StreamMediaFactory.createPlayer(ctx, uri)
            var sv: SurfaceView? = null
            scenario.scenario.onActivity { a -> sv = SurfaceView(a); a.setContentView(FrameLayout(a).apply { addView(sv, FrameLayout.LayoutParams(-1, -1)) }) }
            pl.setVideoSurfaceView(sv)
            pl.setVideoFrameMetadataListener { _, _, _, _ -> rendered.incrementAndGet() }
            pl.addListener(object : Player.Listener { override fun onRenderedFirstFrame() { first.countDown() } })
            StreamMediaFactory.setMedia(pl, uri, title = title)
            pl.repeatMode = Player.REPEAT_MODE_ALL
            pl.prepare(); pl.playWhenReady = true
            player = pl; pl
        }
        assertTrue("first frame", first.await(60, TimeUnit.SECONDS))
        // Off: the frames the player renders a second (no effect in the chain, so every frame reaches the listener).
        main { dev.asfakul.yumeiro.ui.screens.video.applyEngineLevel(p, null, upscale = false) }
        SystemClock.sleep(1_500)
        val n0 = rendered.get(); val t0 = main { p.currentPosition }
        SystemClock.sleep(3_000)
        val off = (rendered.get() - n0) * 1000.0 / (main { p.currentPosition } - t0).coerceAtLeast(1)
        // On: the frames the pass hands on a second of playback, real and in-between (the effect chain renders
        // them; Media3 does not report effect frames to the metadata listener).
        PictureLook.save(ctx, PictureLook.Profile(interp = PictureLook.Interp.FPS60, intensity = PictureLook.Intensity.HIGH), false, null)
        main { dev.asfakul.yumeiro.ui.screens.video.applyEngineLevel(p, null, upscale = false) }
        SystemClock.sleep(2_000)
        val o0 = FrameBlend.outputFrames; val m0 = FrameBlend.blendedFrames; val s0 = main { p.currentPosition }
        var notReady = 0
        repeat(8) { SystemClock.sleep(500); if (main { p.playbackState } != Player.STATE_READY) notReady++ }
        val adv = (main { p.currentPosition } - s0).coerceAtLeast(1)
        val out = (FrameBlend.outputFrames - o0) * 1000.0 / adv
        val mid = (FrameBlend.blendedFrames - m0) * 1000.0 / adv
        log("GR42_MOTION fps off=${"%.1f".format(off)} pass=${"%.1f".format(out)} inBetween=${"%.1f".format(mid)} advance=${adv}ms notReady=$notReady screen=${FluidMotion.screen.value}")
        assertTrue("frames rendered with smoothing Off ($off a second)", off > 10)
        assertTrue("playback kept moving with the motion search on (${adv} ms in 4 s, not ready $notReady)", adv > 3_000 && notReady == 0)
        assertTrue("the search keeps up: ${"%.1f".format(out - mid)} real frames a second vs ${"%.1f".format(off)} Off", out - mid >= off * 0.8)
        assertTrue("one in-between frame per real frame: ${"%.1f".format(mid)} vs ${"%.1f".format(out - mid)}", mid >= (out - mid) * 0.8)
        log("GR42_MOTION_RESULT PASS")
    }
}
