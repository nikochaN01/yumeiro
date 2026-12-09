/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import dev.asfakul.yumeiro.l10n.tr
import dev.asfakul.yumeiro.R
import dev.asfakul.yumeiro.security.TrustedSources
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Precompiled once (R15 audit): these ran a regex compile on every call.
private val RX_UPDATEMANAGER_HOT_1 = Regex("[^A-Za-z0-9._-]")

/** Updater task: hosts the streaming downloader may fetch from (GitHub release files, or the optional Yumeiro mirror). */
internal fun isStreamHostAllowed(url: String): Boolean = TrustedSources.isGitHubDownloadHost(url) || UpdateConfig.isTrustedMirror(url)

/** Updater task: the asset's official download links, mirror first; anything else is dropped. */
internal fun streamUrls(asset: ApkAsset): List<String> =
    (asset.mirrorUrls + asset.browserUrl + asset.apiUrl).filter { it.isNotBlank() && isStreamHostAllowed(it) }.distinct()

/**
 * Process-wide coordinator for checking, downloading and installing updates from GitHub Releases.
 *
 * Downloads run in the system [DownloadManager], so they continue when the dialog is dismissed
 * ("Download in background"), survive process death, and show native progress in the shade.
 */
class UpdateManager private constructor(context: Context) {

    private val app = context.applicationContext
    private val prefs = UpdatePreferences(app)
    // Round 12: the phone app running on a TV fetches Yumeiro TV (same package: it installs over).
    private val client = GitHubReleaseClient(wantTv = { wantsTvEdition() })
    // Updater task: Yumeiro's cached manifest first; GitHub directly only when it can't be used.
    private val manifest = UpdateManifestClient(prefs.manifestCache)
    /** Updater task: the last good answer (time, channel+edition, release) for the 60-second manual reuse. */
    @Volatile private var lastAnswer: Triple<Long, String, ReleaseInfo>? = null

    /** The TV app, or the phone app on a device that is a TV. */
    internal fun wantsTvEdition(): Boolean =
        dev.asfakul.yumeiro.Edition.isTv || runCatching { dev.asfakul.yumeiro.ui.tv.TvMode.detect(app) }.getOrDefault(false)
    private val downloadManager = app.getSystemService(DownloadManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** Whether the update popup is currently shown (independent from the download state). */
    private val _dialogVisible = MutableStateFlow(false)
    val dialogVisible: StateFlow<Boolean> = _dialogVisible.asStateFlow()

    private val _autoCheck = MutableStateFlow(prefs.autoCheckEnabled)
    val autoCheckEnabled: StateFlow<Boolean> = _autoCheck.asStateFlow()

    private val _lastChecked = MutableStateFlow(prefs.lastCheckedAt)
    val lastCheckedAt: StateFlow<Long> = _lastChecked.asStateFlow()

    // R28 item 36: loaded before any check, so the very first check already uses the right channel.
    private val _betaUpdates = MutableStateFlow(prefs.betaUpdates.also { UpdateConfig.betaUpdates = it })
    val betaUpdates: StateFlow<Boolean> = _betaUpdates.asStateFlow()

    /** R28 item 36: set by [returnToStable] when the newest Stable is older than this Beta (Android blocks that). */
    private val _rollback = MutableStateFlow<RollbackState?>(null)
    val rollback: StateFlow<RollbackState?> = _rollback.asStateFlow()

    val isBetaBuild: Boolean get() = UpdateConfig.isBetaBuild

    val usesAuthenticatedChannel: Boolean get() = UpdateConfig.hasToken
    val currentVersionName: String get() = UpdateConfig.currentVersionName
    val releasesPageUrl: String get() = UpdateConfig.releasesPage

    private val _seamless = MutableStateFlow(prefs.seamlessUpdates)
    val seamlessUpdates: StateFlow<Boolean> = _seamless.asStateFlow()

    /** True while the current download/install was started silently (no popup, no prompts). */
    private var silentFlow = false
    private var idleInstallJob: Job? = null

    private var checkJob: Job? = null
    private var pollJob: Job? = null
    private var startupDone = false

    // ------------------------------------------------------------------------------- lifecycle

    /** Called once per process from MainActivity: restores downloads and runs the auto-check. */
    fun onAppStart(autoCheckAllowedForBuild: Boolean) {
        if (startupDone) return
        startupDone = true
        cleanupStaleApks()
        // N3-1: restoring asks the system DownloadManager (a provider call) — never on the main thread.
        scope.launch {
            // R28 item 36: the old separate Beta app is still here: say once that its data can come over.
            withContext(Dispatchers.IO) { runCatching { LegacyBetaMigration.postInboxOnce(app) } }
            if (restoreDownload()) return@launch
            if (!autoCheckAllowedForBuild || !prefs.autoCheckEnabled) return@launch
            val now = System.currentTimeMillis()
            if (!autoCheckDue(now, prefs.lastCheckedAt, prefs.nextAutoCheckAt)) {
                // Updater task: inside the 6-hour window no network call; an update found earlier is offered again.
                showRememberedUpdate()
                return@launch
            }
            // Updater task: a short random wait, so installs that start together don't all check in the same second.
            delay(kotlin.random.Random.nextLong(STARTUP_DELAY_MIN_MS, STARTUP_DELAY_MAX_MS))
            checkForUpdates(userInitiated = false)
        }
    }

    /** Updater task: the update found by the last check, while it is still newer than this app. */
    private fun showRememberedUpdate() {
        val r = ReleaseCodec.decode(prefs.lastAvailable) ?: return
        if (!isNewer(r) || !sameChannel(r)) { prefs.lastAvailable = null; return }
        if (_state.value !is UpdateState.Idle) return
        _state.value = UpdateState.Available(r)
        if (!prefs.isSnoozed(r.versionName)) _dialogVisible.value = true
    }

    private fun sameChannel(r: ReleaseInfo): Boolean =
        UpdateConfig.isBeta || !r.tagName.startsWith(UpdateConfig.BETA_TAG_PREFIX)

    private fun answerKey(): String = UpdateConfig.manifestChannel + "/" + (if (wantsTvEdition()) "tv" else "phone")

    /**
     * Updater task: one release lookup. The manifest on Yumeiro's server first (no GitHub API call from the app);
     * GitHub directly when the manifest can't be used (server down, old schema, missing edition), never when our
     * server asked to slow down. The old Beta app's bridge build keeps the GitHub path (the manifest leaves its files out).
     */
    private suspend fun fetchRelease(): ReleaseInfo = withContext(Dispatchers.IO) {
        if (!dev.asfakul.yumeiro.BuildConfig.LEGACY_BETA_BRIDGE) {
            try {
                return@withContext manifest.fetch(UpdateConfig.manifestChannel, wantsTvEdition(), GitHubReleaseClient.deviceAbis())
            } catch (e: UpdateManifestClient.RateLimited) {
                prefs.nextAutoCheckAt = System.currentTimeMillis() + e.retryAfterMs
                throw GitHubReleaseClient.UpdateCheckException(tr(R.string.too_many_update_checks_right_now, "Too many update checks right now. Please try again in a few minutes."), e)
            } catch (e: UpdateManifestClient.Unavailable) {
                android.util.Log.i("YuUpdater", "manifest unavailable, asking GitHub: ${e.message}")
            }
        }
        client.fetchLatestRelease()
    }

    private fun onCheckFailed() {
        val f = (prefs.checkFailures + 1).coerceAtMost(10)
        prefs.checkFailures = f
        val next = System.currentTimeMillis() + backoffMs(f, kotlin.random.Random.nextDouble())
        if (next > prefs.nextAutoCheckAt) prefs.nextAutoCheckAt = next
    }

    private fun onCheckOk(release: ReleaseInfo, newer: Boolean) {
        prefs.checkFailures = 0
        prefs.nextAutoCheckAt = 0
        prefs.lastAvailable = if (newer) ReleaseCodec.encode(release) else null
        lastAnswer = Triple(System.currentTimeMillis(), answerKey(), release)
    }

    fun setSeamlessUpdates(enabled: Boolean) {
        prefs.seamlessUpdates = enabled
        _seamless.value = enabled
    }

    /** Seamless mode is possible only when "Install unknown apps" is already allowed. */
    private fun canGoSilent(): Boolean = false // the user always confirms updates

    /**
     * Called by [AppVisibility] whenever the app moves to the background. A silently downloaded
     * update is installed only then (and only when nothing is playing), so the user is never
     * kicked out of the app — the next launch simply opens the new version.
     */
    internal fun onAppBackgrounded() {
        val s = _state.value as? UpdateState.ReadyToInstall ?: return
        if (!silentFlow) return
        idleInstallJob?.cancel()
        idleInstallJob = scope.launch {
            // Short grace period (rotation, share sheets, quick app switches), then wait for silence.
            delay(IDLE_GRACE_MS)
            while (isActive && (AppVisibility.isForeground || isMediaPlaying())) delay(IDLE_RECHECK_MS)
            if (!isActive || _state.value != s) return@launch
            prefs.pendingUpdatedVersion = s.release.versionName
            install()
        }
    }

    internal fun onAppForegrounded() { idleInstallJob?.cancel() }

    private fun isMediaPlaying(): Boolean = runCatching {
        app.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == true
    }.getOrDefault(false)

    internal val isSilentFlow: Boolean get() = silentFlow

    /**
     * R28 item 36: the "Beta updates" switch. Changing it forgets what the other channel found (a Beta waiting or
     * downloading is dropped when Betas are turned off) and checks again; nothing is uninstalled, no data is touched.
     */
    fun setBetaUpdates(enabled: Boolean, check: Boolean = true) {
        prefs.betaUpdates = enabled
        UpdateConfig.betaUpdates = enabled
        _betaUpdates.value = enabled
        _rollback.value = null
        lastAnswer = null
        prefs.lastAvailable = null
        checkJob?.cancel()
        val pending = when (val s = _state.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Downloading -> s.release
            is UpdateState.ReadyToInstall -> s.release
            is UpdateState.Failed -> s.release
            else -> null
        }
        if (!enabled && pending != null && pending.tagName.startsWith(UpdateConfig.BETA_TAG_PREFIX)) {
            pollJob?.cancel()
            val id = prefs.downloadId
            if (id >= 0) runCatching { downloadManager.remove(id) }
            if (prefs.downloadEngine == ENGINE_STREAM) { prefs.downloadEngine = ""; runCatching { UpdateDownloadWorker.cancel(app) }; deletePartFiles() }
            prefs.clearDownload()
            UpdateNotifier.cancel(app)
        }
        if (_state.value !is UpdateState.Installing) _state.value = UpdateState.Idle
        prefs.clearSnooze()
        if (check) checkForUpdates(userInitiated = true)
    }

    /**
     * R28 item 36, rollback: turns Beta updates off and looks for the newest Stable. If it is newer than this Beta it is
     * offered as a normal update. If not, Android refuses to install an older versionCode over a newer one, so
     * [rollback] tells the UI to guide the user: save a backup, remove this Beta, install the Stable, restore.
     */
    fun returnToStable() {
        setBetaUpdates(false, check = false)
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            _state.value = UpdateState.Checking
            try {
                val release = fetchRelease()
                markChecked()
                onCheckOk(release, isNewer(release))
                if (isNewer(release)) {
                    _state.value = UpdateState.Available(release)
                    _dialogVisible.value = true
                } else {
                    _state.value = UpdateState.UpToDate(System.currentTimeMillis())
                    if (UpdateConfig.isBetaBuild) _rollback.value = RollbackState(release)
                }
            } catch (t: Throwable) {
                _state.value = UpdateState.Failed(dev.asfakul.yumeiro.online.OnlineErrors.friendly(t, tr(R.string.update_check_failed, "Update check failed.")))
            }
        }
    }

    fun dismissRollback() { _rollback.value = null }

    fun setAutoCheckEnabled(enabled: Boolean) {
        prefs.autoCheckEnabled = enabled
        _autoCheck.value = enabled
    }

    // ---------------------------------------------------------------------------------- check

    fun checkForUpdates(userInitiated: Boolean) {
        val current = _state.value
        if (current is UpdateState.Downloading || current is UpdateState.Installing) {
            if (userInitiated) _dialogVisible.value = true
            return
        }
        if (current is UpdateState.ReadyToInstall && userInitiated) {
            _dialogVisible.value = true
            return
        }
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            _state.value = UpdateState.Checking
            try {
                // Updater task: a second tap within a minute reuses the answer instead of asking the network again.
                val reuse = lastAnswer?.takeIf { userInitiated && it.second == answerKey() &&
                    System.currentTimeMillis() - it.first in 0 until UpdateConfig.MANUAL_REUSE_MS }?.third
                val release = reuse ?: fetchRelease()
                if (reuse == null) { markChecked(); onCheckOk(release, isNewer(release)) }
                if (isNewer(release)) {
                    _state.value = UpdateState.Available(release)
                    runCatching {
                        dev.asfakul.yumeiro.notify.Inbox.add(app, dev.asfakul.yumeiro.notify.Inbox.Item(
                            id = "update-${release.versionName}", kind = dev.asfakul.yumeiro.notify.Inbox.Kind.UPDATE,
                            title = if (GitHubReleaseClient.isTvAsset(release.asset.name) && !dev.asfakul.yumeiro.Edition.isTv) tr(R.string.yumeiro_tv_is_ready_for_this, "Yumeiro TV is ready for this TV") else "Yumeiro v${release.versionName} is available",
                            body = tr(R.string.tap_to_see_whats_new_and, "Tap to see what's new and update. Nothing installs without your OK."),
                            at = System.currentTimeMillis(), link = "update",
                        ))
                    }
                    if (userInitiated) prefs.clearSnooze()
                    if (userInitiated || !prefs.isSnoozed(release.versionName)) _dialogVisible.value = true
                } else {
                    _state.value = UpdateState.UpToDate(System.currentTimeMillis())
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                onCheckFailed()
                // Silent on automatic checks: never bother the user with a popup for a failed check.
                _state.value = if (userInitiated) {
                    UpdateState.Failed(dev.asfakul.yumeiro.online.OnlineErrors.friendly(t, tr(R.string.update_check_failed, "Update check failed.")))
                } else UpdateState.Idle
            }
        }
    }

    private fun isNewer(release: ReleaseInfo): Boolean {
        // A different app for this device (phone build on a TV): offer it even at the same version.
        if (GitHubReleaseClient.isTvAsset(release.asset.name) != dev.asfakul.yumeiro.Edition.isTv) return true
        val code = release.versionCode
        if (code != null && code > 0) return code > UpdateConfig.currentVersionCode
        return SemVer.isNewer(release.versionName, UpdateConfig.currentVersionName)
    }

    private fun markChecked() {
        val now = System.currentTimeMillis()
        prefs.lastCheckedAt = now
        _lastChecked.value = now
    }

    // ------------------------------------------------------------------------------- dialog

    fun showDialog() { _dialogVisible.value = true }

    /** "Remind me later": hide the popup and snooze this version for 24 hours. */
    fun remindLater() {
        (_state.value as? UpdateState.Available)?.let {
            prefs.snooze(it.release.versionName, System.currentTimeMillis() + SNOOZE_MS)
        }
        _dialogVisible.value = false
    }

    /** Hide the popup while the download keeps running in the system DownloadManager. */
    fun continueInBackground() { _dialogVisible.value = false }

    fun dismissDialog() {
        _dialogVisible.value = false
        val s = _state.value
        if (s is UpdateState.Failed || s is UpdateState.UpToDate) _state.value = UpdateState.Idle
    }

    // ----------------------------------------------------------------------------- download

    fun startDownload() = startDownload(silent = false)

    private fun startDownload(silent: Boolean) {
        silentFlow = silent
        val release = when (val s = _state.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Failed -> s.release ?: return
            else -> return
        }
        scope.launch {
            _state.value = UpdateState.Downloading(release, 0, release.asset.sizeBytes, 0, queued = true, stage = DownloadStage.PREPARING)
            // Updater task: Yumeiro's own resumable download; the system DownloadManager stays for token downloads.
            if (release.source != UpdateSource.AUTHENTICATED) { startStreamDownload(release, silent); return@launch }
            try {
                // N3-1: folder listing/deleting and the DownloadManager calls are disk/IO work: IO thread.
                val dir = withContext(Dispatchers.IO) { updatesDir()?.also { d -> d.listFiles()?.forEach { it.delete() } } }
                    ?: throw IllegalStateException("Storage is not available.")
                val target = File(dir, safeFileName(release))
                val resolved = client.resolveDownload(release)
                if (!TrustedSources.isGitHubDownloadHost(resolved.url)) {
                    throw IllegalStateException("Update stopped: the download link isn't from the official Yumeiro release.")
                }
                val request = DownloadManager.Request(Uri.parse(resolved.url))
                    .setTitle("Yumeiro ${release.tagName}")
                    .setDescription(tr(R.string.downloading_update, "Downloading update…"))
                    .setMimeType(APK_MIME)
                    // Always visible: an update download is never hidden from the user. Item 50: Yumeiro shows the
                    // progress itself (a tap opens the update window; the system's own notification can't open the
                    // app). Without notification permission the system's notification stays, as before.
                    .setNotificationVisibility(if (UpdateNotifier.canNotify(app)) DownloadManager.Request.VISIBILITY_HIDDEN else DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)
                    .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, "updates/${target.name}")
                if (resolved.needsAuthHeader) {
                    request.addRequestHeader("Authorization", "Bearer ${UpdateConfig.token}")
                    request.addRequestHeader("Accept", "application/octet-stream")
                }
                val id = withContext(Dispatchers.IO) { downloadManager.enqueue(request) }
                prefs.downloadId = id
                prefs.downloadRelease = ReleaseCodec.encode(release)
                prefs.downloadSilent = silent
                UpdateNotifier.cancel(app)
                pollDownload(id, release)
            } catch (t: Throwable) {
                prefs.clearDownload()
                _state.value = UpdateState.Failed(dev.asfakul.yumeiro.online.OnlineErrors.friendly(t, tr(R.string.couldnt_start_the_download, "Couldn't start the download.")), release)
            }
        }
    }

    /**
     * Updater task: the download runs in [UpdateDownloadWorker] (Yumeiro's resumable downloader). Other files in the
     * updates folder go; this file's `.part` stays, so "Retry" after a failure goes on where it stopped.
     */
    private suspend fun startStreamDownload(release: ReleaseInfo, silent: Boolean) {
        try {
            val name = safeFileName(release)
            withContext(Dispatchers.IO) {
                val dir = updatesDir() ?: throw IllegalStateException("Storage is not available.")
                dir.listFiles()?.forEach { if (it.name != "$name.part") it.delete() }
            }
            // Refused before anything is queued (old files already cleared), as on the DownloadManager path: only
            // official links (GitHub, or the optional Yumeiro mirror) are ever handed to the downloader.
            if (streamUrls(release.asset).isEmpty()) {
                throw IllegalStateException("Update stopped: the download link isn't from the official Yumeiro release.")
            }
            prefs.clearDownload()
            prefs.downloadRelease = ReleaseCodec.encode(release)
            prefs.downloadSilent = silent
            prefs.downloadEngine = ENGINE_STREAM
            UpdateNotifier.cancel(app)
            _state.value = UpdateState.Downloading(release, 0, release.asset.sizeBytes, 0, queued = true, stage = DownloadStage.STARTING)
            UpdateDownloadWorker.enqueue(app)
        } catch (t: Throwable) {
            prefs.clearDownload()
            _state.value = UpdateState.Failed(dev.asfakul.yumeiro.online.OnlineErrors.friendly(t, tr(R.string.couldnt_start_the_download, "Couldn't start the download.")), release)
        }
    }

    /**
     * Updater task: the body of [UpdateDownloadWorker]. Streams the file with [ApkDownloader], shows progress at most
     * every 200 ms, then hands the file to the same checks as before (SHA-256, signing certificate) in [onFileReady].
     */
    internal suspend fun runStreamDownload(
        isStopped: () -> Boolean,
        foreground: suspend (tag: String, done: Long, total: Long, waiting: Boolean) -> Boolean,
    ) {
        if (prefs.downloadEngine != ENGINE_STREAM) return
        val release = ReleaseCodec.decode(prefs.downloadRelease) ?: run { prefs.clearDownload(); return }
        silentFlow = prefs.downloadSilent
        val dir = withContext(Dispatchers.IO) { updatesDir() }
        if (dir == null) {
            prefs.clearDownload()
            _state.value = UpdateState.Failed(tr(R.string.couldnt_start_the_download, "Couldn't start the download."), release)
            return
        }
        val target = File(dir, safeFileName(release))
        val part = File(target.path + ".part")
        val size = release.asset.sizeBytes
        val fg = foreground(release.tagName, 0, size, true)
        if (!fg) UpdateNotifier.notifyProgress(app, release.tagName, 0, size, true)
        if (_state.value !is UpdateState.Downloading) {
            val have = withContext(Dispatchers.IO) { part.length() }
            _state.value = UpdateState.Downloading(release, have, size, 0, queued = true, stage = DownloadStage.STARTING)
        }
        val urls = streamUrls(release.asset)
        if (urls.isEmpty()) {
            prefs.clearDownload()
            _state.value = UpdateState.Failed("Update stopped: the download link isn't from the official Yumeiro release.", release)
            return
        }
        val downloader = ApkDownloader(hostAllowed = ::isStreamHostAllowed)
        var lastPct = -1
        val userCancelled = { prefs.downloadEngine != ENGINE_STREAM }
        try {
            val file = withContext(Dispatchers.IO) {
                downloader.download(urls, target, size, isCancelled = { isStopped() || userCancelled() }) { p ->
                    if (userCancelled()) return@download
                    val total = if (p.total > 0) p.total else size
                    _state.value = UpdateState.Downloading(release, p.downloaded, total, p.bytesPerSecond, queued = false,
                        stage = if (p.downloaded == 0L) DownloadStage.STARTING else DownloadStage.DOWNLOADING)
                    val pct = if (total > 0) (p.downloaded * 100 / total).toInt() else -1
                    if (pct != lastPct) {
                        lastPct = pct
                        if (fg) scope.launch { foreground(release.tagName, p.downloaded, total, false) }
                        else UpdateNotifier.notifyProgress(app, release.tagName, p.downloaded, total, false)
                    }
                }
            }
            if (userCancelled()) return
            onFileReady(release, file, file.length())
        } catch (c: java.util.concurrent.CancellationException) {
            if (userCancelled()) {
                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { part.delete() }
            } else {
                // Stopped by Android (no network, the system ended the work): WorkManager runs it again later and the
                // .part file is resumed then.
                _state.value = UpdateState.Downloading(release, part.length(), size, 0, queued = true, stage = DownloadStage.WAITING_FOR_NETWORK)
            }
            throw c
        } catch (t: Throwable) {
            if (userCancelled()) return
            UpdateNotifier.cancel(app)
            prefs.clearDownload() // the .part file stays: "Retry" resumes it
            val msg = dev.asfakul.yumeiro.online.OnlineErrors.friendly(t, tr(R.string.couldnt_start_the_download, "Couldn't start the download."))
            if (silentFlow) {
                _state.value = UpdateState.Available(release)
            } else {
                _state.value = UpdateState.Failed(msg, release)
                if (!_dialogVisible.value) UpdateNotifier.notifyFailed(app, msg)
            }
        }
    }

    private fun deletePartFiles() {
        scope.launch(Dispatchers.IO) { updatesDir()?.listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() } }
    }

    fun cancelDownload() {
        pollJob?.cancel()
        if (prefs.downloadEngine == ENGINE_STREAM) {
            prefs.downloadEngine = "" // seen by the running download at its next chunk
            runCatching { UpdateDownloadWorker.cancel(app) }
            deletePartFiles()
        }
        val id = prefs.downloadId
        if (id >= 0) runCatching { downloadManager.remove(id) }
        UpdateNotifier.cancel(app)
        val release = (state.value as? UpdateState.Downloading)?.release
        prefs.clearDownload()
        _state.value = release?.let { UpdateState.Available(it) } ?: UpdateState.Idle
    }

    private fun pollDownload(id: Long, release: ReleaseInfo) {
        pollJob?.cancel()
        pollJob = scope.launch {
            var lastBytes = 0L
            var lastTime = System.currentTimeMillis()
            var speed = 0L
            var lastPct = -2
            var lastQueued = false
            while (isActive) {
                val snap = withContext(Dispatchers.IO) { query(id) }
                if (snap == null) {
                    // Removed externally (e.g. user cancelled from the notification shade).
                    UpdateNotifier.cancel(app)
                    prefs.clearDownload()
                    _state.value = UpdateState.Available(release)
                    return@launch
                }
                when (snap.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> { onDownloadFinished(release, snap); return@launch }
                    DownloadManager.STATUS_FAILED -> {
                        UpdateNotifier.cancel(app)
                        prefs.clearDownload()
                        val msg = UpdateStatusText.downloadFailed(snap.reason)
                        if (silentFlow) {
                            // Silent attempt failed: stay quiet, the next check retries.
                            _state.value = UpdateState.Available(release)
                        } else {
                            _state.value = UpdateState.Failed(msg, release)
                            if (!_dialogVisible.value) UpdateNotifier.notifyFailed(app, msg)
                        }
                        return@launch
                    }
                    else -> {
                        val now = System.currentTimeMillis()
                        val dt = now - lastTime
                        if (dt >= 1000) {
                            speed = ((snap.downloaded - lastBytes) * 1000 / dt).coerceAtLeast(0)
                            lastBytes = snap.downloaded
                            lastTime = now
                        }
                        val total = if (snap.total > 0) snap.total else release.asset.sizeBytes
                        val queued = snap.status == DownloadManager.STATUS_PENDING || snap.status == DownloadManager.STATUS_PAUSED
                        _state.value = UpdateState.Downloading(
                            release, snap.downloaded, total, speed,
                            queued = queued,
                            stage = UpdateStatusText.stageOf(snap.status, snap.reason, snap.downloaded),
                        )
                        val pct = if (total > 0) (snap.downloaded * 100 / total).toInt() else -1
                        if (pct != lastPct || queued != lastQueued) { lastPct = pct; lastQueued = queued; UpdateNotifier.notifyProgress(app, release.tagName, snap.downloaded, total, queued) }
                    }
                }
                delay(POLL_MS)
            }
        }
    }

    private suspend fun onDownloadFinished(release: ReleaseInfo, snap: Snapshot) {
        UpdateNotifier.cancel(app) // the progress; "ready" / "failed" replace it when they're due
        val file = snap.localUri?.let { Uri.parse(it).path }?.let(::File)
            ?: withContext(Dispatchers.IO) { File(updatesDir(), safeFileName(release)) }
        onFileReady(release, file, if (snap.total > 0) snap.total else release.asset.sizeBytes)
    }

    /** The downloaded file (either engine): checksum and signature first, then ready to install. */
    private suspend fun onFileReady(release: ReleaseInfo, file: File, total: Long) {
        UpdateNotifier.cancel(app)
        try {
            _state.value = UpdateState.Downloading(release, total, total, 0, stage = DownloadStage.VERIFYING)
            withContext(Dispatchers.IO) { ApkInstaller.verify(app, file, release.asset.sha256) }
            _state.value = UpdateState.ReadyToInstall(release, file.absolutePath)
            if (silentFlow && ApkInstaller.canInstallPackages(app)) {
                // No popup and no notification: install as soon as the app is idle.
                if (!AppVisibility.isForeground) onAppBackgrounded()
            } else if (canGoSilent()) {
                // The user already said "Update": no second "Install now" step, go straight on.
                install()
            } else if (!_dialogVisible.value) {
                UpdateNotifier.notifyReady(app, release.versionName)
            }
        } catch (t: Throwable) {
            withContext(Dispatchers.IO) { file.delete() }
            prefs.clearDownload()
            val msg = t.message ?: tr(R.string.the_downloaded_update_could_not_be, "The downloaded update could not be verified.")
            if (silentFlow) {
                _state.value = UpdateState.Idle
            } else {
                _state.value = UpdateState.Failed(msg, release)
                if (!_dialogVisible.value) UpdateNotifier.notifyFailed(app, msg)
            }
        }
    }

    /** Entry point from [DownloadCompleteReceiver] (may run in a fresh process). */
    internal fun onSystemDownloadComplete(id: Long, done: () -> Unit) {
        if (id != prefs.downloadId) { done(); return }
        val release = ReleaseCodec.decode(prefs.downloadRelease)
        if (release == null) { done(); return }
        scope.launch {
            try {
                if (pollJob?.isActive == true) return@launch // in-process poller will handle it
                val snap = withContext(Dispatchers.IO) { query(id) } ?: return@launch
                if (snap.status == DownloadManager.STATUS_SUCCESSFUL) onDownloadFinished(release, snap)
            } finally {
                done()
            }
        }
    }

    // ------------------------------------------------------------------------------ install

    /** Returns false when the user must first allow "Install unknown apps" for Yumeiro. */
    fun needsInstallPermission(): Boolean = !ApkInstaller.canInstallPackages(app)

    fun installPermissionIntent() = ApkInstaller.unknownSourcesSettingsIntent(app)

    fun install() {
        val s = _state.value as? UpdateState.ReadyToInstall ?: return
        scope.launch {
            _state.value = UpdateState.Installing(s.release)
            // UPD-MSG-1: remember the version for every install (not only silent ones), so the new version can say
            // "Update completed" once Android has replaced the app.
            prefs.pendingUpdatedVersion = s.release.versionName
            try {
                val file = File(s.apkPath)
                ApkInstaller.verify(app, file, s.release.asset.sha256)
                ApkInstaller.install(app, file)
                UpdateNotifier.cancel(app)
            } catch (t: Throwable) {
                prefs.pendingUpdatedVersion = null
                _state.value = UpdateState.Failed(dev.asfakul.yumeiro.online.OnlineErrors.friendly(t, tr(R.string.the_update_couldnt_be_installed, "The update couldn't be installed.")), s.release)
            }
        }
    }

    /**
     * The system still wants a confirmation (Android 9–11, or a device that ignores
     * USER_ACTION_NOT_REQUIRED). In the foreground we show it right away; in the background we
     * post a quiet notification instead of throwing a dialog over whatever the user is doing.
     */
    internal fun onUserActionRequired(confirm: Intent) {
        if (AppVisibility.isForeground || !silentFlow) {
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { app.startActivity(confirm); return } catch (_: Exception) { }
        }
        val s = _state.value
        if (s is UpdateState.Installing) scope.launch { restoreDownload() }
        prefs.pendingUpdatedVersion = null
        (s as? UpdateState.Installing)?.release?.let { UpdateNotifier.notifyReady(app, it.versionName) }
    }

    internal fun onInstallSucceeded() {
        prefs.clearDownload()
        _dialogVisible.value = false
    }

    internal fun onInstallCancelled() {
        prefs.pendingUpdatedVersion = null
        val s = _state.value
        if (s is UpdateState.Installing) scope.launch { restoreDownload() }
    }

    internal fun onInstallFailed(message: String) {
        prefs.pendingUpdatedVersion = null
        val release = (state.value as? UpdateState.Installing)?.release
        if (silentFlow && !AppVisibility.isForeground) {
            // Background attempt: don't pop a dialog; fall back to the normal flow next launch.
            silentFlow = false
            prefs.clearDownload()
            _state.value = release?.let { UpdateState.Available(it) } ?: UpdateState.Idle
            return
        }
        _state.value = UpdateState.Failed(message, release)
        _dialogVisible.value = true
    }

    // ------------------------------------------------------------------------------ helpers

    /** Restores an in-flight or finished download after process restart. Returns true if found. */
    private suspend fun restoreDownload(): Boolean {
        if (prefs.downloadEngine == ENGINE_STREAM) {
            val release = ReleaseCodec.decode(prefs.downloadRelease) ?: run { prefs.clearDownload(); return false }
            silentFlow = false
            if (!isNewer(release)) { prefs.clearDownload(); return false }
            val target = withContext(Dispatchers.IO) { updatesDir()?.let { File(it, safeFileName(release)) } } ?: run { prefs.clearDownload(); return false }
            if (withContext(Dispatchers.IO) { target.exists() }) {
                scope.launch { onFileReady(release, target, target.length()) }
                return true
            }
            val have = withContext(Dispatchers.IO) { File(target.path + ".part").length() }
            _state.value = UpdateState.Downloading(release, have, release.asset.sizeBytes, 0, queued = true, stage = DownloadStage.STARTING)
            UpdateDownloadWorker.enqueue(app) // KEEP: joins the work WorkManager already restarted
            return true
        }
        val id = prefs.downloadId
        val release = ReleaseCodec.decode(prefs.downloadRelease)
        if (id < 0 || release == null) return false
        silentFlow = false // silent installs removed; a restored download always asks the user
        if (!isNewer(release)) { prefs.clearDownload(); return false }
        val snap = withContext(Dispatchers.IO) { query(id) } ?: run { prefs.clearDownload(); return false }
        return when (snap.status) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                scope.launch { onDownloadFinished(release, snap) }
                true
            }
            DownloadManager.STATUS_FAILED -> { prefs.clearDownload(); false }
            else -> {
                _state.value = UpdateState.Downloading(release, snap.downloaded, snap.total, 0, queued = true)
                pollDownload(id, release)
                true
            }
        }
    }

    private fun cleanupStaleApks() {
        if (prefs.downloadId >= 0 || prefs.downloadRelease != null) return
        // R15: listing and deleting files is disk I/O; StrictMode flagged it on the main thread at startup.
        scope.launch(Dispatchers.IO) { updatesDir()?.listFiles()?.forEach { it.delete() } }
    }

    private fun updatesDir(): File? =
        app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "updates") }?.apply { mkdirs() }

    private fun safeFileName(release: ReleaseInfo): String =
        release.asset.name.replace(RX_UPDATEMANAGER_HOT_1, "_").ifBlank { "update.apk" }

    private data class Snapshot(
        val status: Int, val reason: Int, val downloaded: Long, val total: Long, val localUri: String?,
    )

    private fun query(id: Long): Snapshot? {
        val cursor: Cursor = runCatching { downloadManager.query(DownloadManager.Query().setFilterById(id)) }
            .getOrNull() ?: return null
        return runCatching { cursor.use { c -> readSnapshot(c) } }.getOrNull()
    }

    private fun readSnapshot(cursor: Cursor): Snapshot? {
        cursor.let { c ->
            if (!c.moveToFirst()) return null
            fun col(name: String) = c.getColumnIndexOrThrow(name)
            return Snapshot(
                status = c.getInt(col(DownloadManager.COLUMN_STATUS)),
                reason = c.getInt(col(DownloadManager.COLUMN_REASON)),
                downloaded = c.getLong(col(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                total = c.getLong(col(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                localUri = c.getString(col(DownloadManager.COLUMN_LOCAL_URI)),
            )
        }
    }


    companion object {
        private const val APK_MIME = "application/vnd.android.package-archive"
        private const val POLL_MS = 400L
        internal const val ENGINE_STREAM = "stream"
        private const val STARTUP_DELAY_MIN_MS = 3_000L
        private const val STARTUP_DELAY_MAX_MS = 20_000L

        /** Updater task: an automatic check is due 6 h after the last good one, and not before a backoff ends. */
        internal fun autoCheckDue(now: Long, lastCheckedAt: Long, nextAllowedAt: Long): Boolean =
            now >= nextAllowedAt && (lastCheckedAt <= 0 || now < lastCheckedAt || now - lastCheckedAt >= UpdateConfig.AUTO_CHECK_INTERVAL_MS)

        /** Updater task: wait after [failures] failed checks in a row: 15 min, 30, 1 h, … up to 6 h, ±20 % jitter. */
        internal fun backoffMs(failures: Int, jitter01: Double): Long {
            val base = (15L * 60 * 1000) shl (failures - 1).coerceIn(0, 5)
            val capped = base.coerceAtMost(UpdateConfig.AUTO_CHECK_INTERVAL_MS)
            return (capped * (0.8 + 0.4 * jitter01)).toLong()
        }
        private const val SNOOZE_MS = 24L * 60 * 60 * 1000
        private const val IDLE_GRACE_MS = 15_000L
        private const val IDLE_RECHECK_MS = 60_000L

        @Volatile private var instance: UpdateManager? = null

        fun get(context: Context): UpdateManager =
            instance ?: synchronized(this) {
                instance ?: UpdateManager(context).also { instance = it }
            }
    }
}
