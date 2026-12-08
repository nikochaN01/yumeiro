/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.asfakul.yumeiro.profiles.Profiles
import dev.asfakul.yumeiro.sources.manga.MangaChapter
import dev.asfakul.yumeiro.sources.manga.MangaDetails
import dev.asfakul.yumeiro.sources.manga.MangaImage
import dev.asfakul.yumeiro.sources.manga.MangaItem
import dev.asfakul.yumeiro.sources.manga.MangaListPage
import dev.asfakul.yumeiro.sources.manga.MangaOffline
import dev.asfakul.yumeiro.sources.manga.MangaOfflineBook
import dev.asfakul.yumeiro.sources.manga.MangaPageRef
import dev.asfakul.yumeiro.sources.manga.MangaProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * r42 (owner: "Downloaded manga showing in every profile"): a chapter downloaded in one profile is that profile's
 * own. Saved in the default profile, it is not listed, found or openable as a saved book in a second profile, and is
 * still there back in the default profile. Real files on the device; log tag YuProfDl42, metrics line GR42_PROFDL.
 */
@RunWith(AndroidJUnit4::class)
class GroupR42ProfileDownloadsDeviceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) = Log.i("YuProfDl42", s)
    private val pid = "yu_test_profdl42"
    private val manga = MangaItem(pid, "yuprof://m", "YuProfile Manga", null)
    private val chapter = MangaChapter("yuprof://m/1", "YuProfile Chapter 1", 1f)
    private var second: String? = null

    private fun png(): ByteArray {
        val b = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0x20, 0x60, 0xE0)) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it); b.recycle() }.toByteArray()
    }

    private val provider = object : MangaProvider {
        override val id = pid
        override val name = "YuProfile test source"
        override val lang = "en"
        override val ecosystem = "test"
        override val nsfw = false
        override val supportsLatest = false
        override val baseUrl: String? = null
        override suspend fun popular(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun latest(page: Int) = MangaListPage(emptyList(), false)
        override suspend fun search(query: String, page: Int) = MangaListPage(emptyList(), false)
        override suspend fun details(url: String) = MangaDetails(pid, url, "YuProfile Manga", null)
        override suspend fun chapters(url: String) = listOf(chapter)
        override suspend fun pages(chapterUrl: String) = (0 until 2).map { MangaPageRef(it, "$chapterUrl/p$it", "yuprof://img/$it") }
        override suspend fun image(page: MangaPageRef) = MangaImage(png(), "image/png")
    }

    private fun mine() = MangaOffline.list(ctx).filter { it.providerId == pid }

    @After fun tearDown() {
        runCatching { Profiles.select(ctx, Profiles.DEFAULT) }
        runCatching { MangaOffline.delete(ctx, pid, chapter.url); MangaOfflineBook.delete(ctx, pid, manga.url) }
        second?.let { id -> runCatching { Profiles.remove(ctx, id) } }
    }

    @Test fun downloadsBelongToTheProfileThatMadeThem() {
        Profiles.select(ctx, Profiles.DEFAULT)
        runBlocking { MangaOffline.save(ctx, provider, manga, chapter) }
        MangaOfflineBook.save(ctx, MangaDetails(pid, manga.url, "YuProfile Manga", null), listOf(chapter))
        val inDefault = mine().size
        assertTrue("saved in the default profile", inDefault == 1 && MangaOfflineBook.get(ctx, pid, manga.url) != null)

        val id = Profiles.add(ctx, "Yu R42 Downloads ${System.nanoTime().toString().takeLast(5)}", dev.asfakul.yumeiro.ui.theme.AccentTone.entries.first()).id
        second = id
        Profiles.select(ctx, id)
        val inSecond = mine().size
        val savedSecond = MangaOffline.saved(ctx, pid, chapter.url)
        val bookSecond = MangaOfflineBook.get(ctx, pid, manga.url)
        Profiles.select(ctx, Profiles.DEFAULT)
        val back = mine().size
        log("GR42_PROFDL default=$inDefault second=$inSecond savedInSecond=${savedSecond != null} bookInSecond=${bookSecond != null} backInDefault=$back")
        assertTrue("the other profile lists none of it (had $inSecond)", inSecond == 0)
        assertNull("the other profile does not find the saved chapter", savedSecond)
        assertNull("the other profile has no saved book for it", bookSecond)
        assertNotNull("still saved in the default profile", MangaOffline.saved(ctx, pid, chapter.url))
        assertTrue("default lists it again", back == 1)
    }
}
