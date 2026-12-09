/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.update

import dev.asfakul.yumeiro.BuildConfig

/** Build-time configuration for the GitHub Releases updater. */
internal object UpdateConfig {
    val owner: String = BuildConfig.UPDATE_REPO_OWNER
    val repo: String = BuildConfig.UPDATE_REPO_NAME

    /** Build channel: "beta" for builds from beta-main (gradle.properties), "stable" otherwise. Same package either way. */
    val channel: String = BuildConfig.UPDATE_CHANNEL

    /** R28 item 36: this installed build is a Beta (its version name carries "-beta.N"). */
    val isBetaBuild: Boolean get() = BuildConfig.VERSION_NAME.contains("-beta.")

    /**
     * R28 item 36: the user's "Beta updates" switch (Settings → Updates), off by default. [UpdateManager] loads it from
     * [UpdatePreferences] before the first check. The old separate Beta app's bridge build always follows Betas.
     */
    @Volatile var betaUpdates: Boolean = false

    /** Whether the updater also offers Beta pre-releases right now. */
    val isBeta: Boolean get() = betaUpdates || BuildConfig.LEGACY_BETA_BRIDGE

    /** Tag prefix of Beta releases (`beta-v2.3.0-beta.7`). Stable tags are `v2.3.0`, so the two never mix. */
    const val BETA_TAG_PREFIX = "beta-v"

    /**
     * Beta updates off: GitHub's latest release, which never is a pre-release. On: the release list, newest first; the
     * client takes the newest Stable or Beta from it ([GitHubReleaseClient.pickRelease]).
     */
    val latestReleaseApi: String
        get() = if (isBeta) "https://api.github.com/repos/$owner/$repo/releases?per_page=40"
        else "https://api.github.com/repos/$owner/$repo/releases/latest"

    val releasesPage: String
        get() = "https://github.com/$owner/$repo/releases"

    /**
     * Read-only GitHub token injected at build time (secret `MT_UPDATER_TOKEN`).
     * Empty when not configured, in which case only the public endpoint is used.
     */
    val token: String by lazy {
        val key = BuildConfig.UPDATER_TOKEN_KEY
        val bytes = BuildConfig.UPDATER_TOKEN_BYTES
        if (bytes.isEmpty()) "" else String(ByteArray(bytes.size) { i -> (bytes[i] xor key).toByte() }, Charsets.UTF_8)
    }

    val hasToken: Boolean get() = token.isNotBlank()

    /** Current installed version name without build-type suffixes such as `-debug`. */
    val currentVersionName: String
        // Group I: a Beta keeps its "-beta.N" part (it tells two Betas of one version apart); build-type suffixes go.
        get() = if (isBetaBuild) BuildConfig.VERSION_NAME.removeSuffix("-debug").removeSuffix("-preview") else BuildConfig.VERSION_NAME.substringBefore('-')

    val currentVersionCode: Long get() = BuildConfig.VERSION_CODE.toLong()

    /** Updater task: Stable or Beta manifest, as the "Beta updates" switch says. */
    val manifestChannel: String get() = if (isBeta) "beta" else "stable"

    /**
     * Updater task: hosts a mirror download may come from (HTTPS only). Only Yumeiro's own download domain; the file is
     * checked against the SHA-256 and the signing certificate afterwards anyway.
     */
    private val MIRROR_HOSTS = setOf("dl.yumeiro.click")

    fun isTrustedMirror(url: String?): Boolean {
        val u = runCatching { java.net.URI(url ?: return false) }.getOrNull() ?: return false
        return u.scheme == "https" && u.host in MIRROR_HOSTS && (u.port == -1 || u.port == 443)
    }

    /** Updater task: automatic checks at most this often (the owner's brief: about 6 hours). */
    const val AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000
    /** Updater task: a manual check this soon after a good one reuses its answer. */
    const val MANUAL_REUSE_MS = 60_000L
}
