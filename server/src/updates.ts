/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
// Updater task: the cached update manifest (GET /v1/updates/stable.json and /v1/updates/beta.json).
//
// GitHub Releases stay the source of truth. One GitHub API call (the release list, conditional with ETag) builds both
// channels; the result is kept in D1 (one row per channel, global) and in the edge cache (per data centre). Apps read
// the manifest, never the GitHub API, so 100k installs cost GitHub a few calls per hour, not one per app start.
// The APK itself is not proxied: the manifest points at the release file URLs (and at a mirror when one is set).

export const MANIFEST_SCHEMA = 1;
/** A manifest older than this is refreshed from GitHub in the background (the cron also refreshes every 10 min). */
export const REFRESH_AFTER_S = 15 * 60;
/** The refresh endpoint (called by the release workflow) does at most one GitHub call per this many seconds. */
export const REFRESH_MIN_GAP_S = 20;
/** Edge cache and client cache: short, so a new release shows within minutes; stale copies cover GitHub outages. */
export const CACHE_CONTROL = "public, max-age=120, s-maxage=120, stale-while-revalidate=600, stale-if-error=86400";

export type Channel = "stable" | "beta";
export type Edition = "phone" | "tv";
const ABIS = ["arm64-v8a", "armeabi-v7a", "x86_64", "x86"];
const SHA = /^[0-9a-f]{64}$/;
const MARKER = /<!--\s*versionCode:\s*(\d+)\s*-->/;
const STABLE_TAG = /^[vV]\d/;
export const BETA_PREFIX = "beta-v";

export interface GhAsset { name: string; size: number; url: string; browser_download_url: string; digest?: string | null; state?: string }
export interface GhRelease {
  tag_name: string; name?: string | null; body?: string | null; draft?: boolean; prerelease?: boolean;
  published_at?: string | null; html_url?: string; assets?: GhAsset[];
}
export interface ManifestAsset { name: string; abi: string | null; size: number; sha256: string; urls: string[]; apiUrl: string }
export interface ManifestRelease {
  tag: string; versionName: string; versionCode: number | null; prerelease: boolean; title: string; notes: string;
  publishedAt: string; htmlUrl: string; assets: ManifestAsset[];
}
export interface Manifest {
  schema: number; channel: Channel; generatedAt: string; source: "github";
  /** Builds older than this versionCode should update before anything else (0 = none). */
  minSupportedVersionCode: number;
  editions: Partial<Record<Edition, ManifestRelease>>;
}

export const isTvAsset = (n: string) => n.toLowerCase().endsWith(".tv.apk");
export function abiOf(n: string): string | null {
  const base = n.toLowerCase().replace(/\.apk$/, "").replace(/\.tv$/, "");
  return ABIS.find((a) => base.endsWith(`-${a}`)) ?? null;
}
/** The one app's files only: never the old separate Beta app's files or the bridge build (those keep the GitHub path). */
export function fitsOneApp(n: string): boolean {
  const s = n.toLowerCase().replace(/^release-/, "");
  return !s.includes("-bridge") && !s.startsWith("yumeiro-beta-");
}
export const versionCodeOf = (r: GhRelease) => { const m = MARKER.exec(r.body ?? ""); return m ? Number(m[1]) : null; };

/** `sha256sum` text → name → hash. */
export function parseSums(text: string | undefined): Map<string, string> {
  const out = new Map<string, string>();
  for (const line of (text ?? "").split("\n")) {
    const [h, n] = line.trim().split(/\s+/, 2);
    if (h && n && SHA.test(h.toLowerCase())) out.set(n.replace(/^\*/, ""), h.toLowerCase());
  }
  return out;
}

/** Joins a mirror base ("https://dl.example/yumeiro") with a tag and a file name. */
export const mirrorUrl = (base: string, tag: string, name: string) => `${base.replace(/\/+$/, "")}/${encodeURIComponent(tag)}/${encodeURIComponent(name)}`;

/**
 * The files of one release for one edition, each with a trusted SHA-256: GitHub's `digest` and the release's
 * SHA256SUMS.txt must agree when both exist; a file with neither is left out (the app refuses unhashed files).
 */
export function editionAssets(r: GhRelease, edition: Edition, sums: Map<string, string>, mirror?: string): ManifestAsset[] {
  const out: ManifestAsset[] = [];
  for (const a of r.assets ?? []) {
    if (!a.name.toLowerCase().endsWith(".apk") || isTvAsset(a.name) !== (edition === "tv") || !fitsOneApp(a.name)) continue;
    const d = a.digest?.startsWith("sha256:") ? a.digest.slice(7).toLowerCase() : null;
    const s = sums.get(a.name) ?? null;
    if (d && s && d !== s) continue; // disagreeing hashes: never offer the file
    const sha = d ?? s;
    if (!sha || !SHA.test(sha)) continue;
    const urls = [...(mirror ? [mirrorUrl(mirror, r.tag_name, a.name)] : []), a.browser_download_url];
    out.push({ name: a.name, abi: abiOf(a.name), size: a.size, sha256: sha, urls, apiUrl: a.url });
  }
  return out;
}

/** Same rule as the app's GitHubReleaseClient.pickRelease: highest versionCode wins; list order breaks ties. */
/**
 * A release is offered only when it is complete: every file uploaded, a SHA256SUMS.txt attached, and (once its text
 * is known) every APK listed in it. A release caught half-way through its upload is skipped, so the manifest keeps
 * pointing at the previous complete one instead of a partial list.
 */
export function isComplete(r: GhRelease, sums?: Map<string, string>): boolean {
  const assets = r.assets ?? [];
  if (assets.some((a) => a.state && a.state !== "uploaded")) return false;
  if (!assets.some((a) => a.name === "SHA256SUMS.txt")) return false;
  if (!sums) return true;
  const apks = assets.filter((a) => a.name.toLowerCase().endsWith(".apk"));
  return sums.size > 0 && apks.every((a) => sums.has(a.name)) && [...sums.keys()].every((n) => assets.some((a) => a.name === n));
}

export function pick(releases: GhRelease[], channel: Channel, edition: Edition, ok: (r: GhRelease) => boolean = () => true): GhRelease | null {
  let best: GhRelease | null = null; let bestCode = -Infinity;
  for (const r of releases) {
    if (r.draft || !ok(r)) continue;
    const beta = r.tag_name.startsWith(BETA_PREFIX);
    const stable = !beta && !r.prerelease && STABLE_TAG.test(r.tag_name);
    if (!(stable || (channel === "beta" && beta))) continue;
    if (!(r.assets ?? []).some((a) => a.name.toLowerCase().endsWith(".apk") && isTvAsset(a.name) === (edition === "tv") && fitsOneApp(a.name))) continue;
    const code = versionCodeOf(r) ?? -Infinity + 1;
    if (best === null || code > bestCode) { best = r; bestCode = code; }
  }
  return best;
}

export function buildManifest(
  releases: GhRelease[], channel: Channel, sumsByTag: Map<string, Map<string, string>>, at: Date, mirror?: string, minSupported = 0,
): Manifest {
  const editions: Partial<Record<Edition, ManifestRelease>> = {};
  for (const e of ["phone", "tv"] as Edition[]) {
    const r = pick(releases, channel, e, (x) => isComplete(x, sumsByTag.get(x.tag_name)));
    if (!r) continue;
    const assets = editionAssets(r, e, sumsByTag.get(r.tag_name) ?? new Map(), mirror);
    if (!assets.length) continue;
    const body = r.body ?? "";
    editions[e] = {
      tag: r.tag_name,
      versionName: r.tag_name.replace(/^beta-/, "").replace(/^[vV]/, ""),
      versionCode: versionCodeOf(r),
      prerelease: r.tag_name.startsWith(BETA_PREFIX),
      title: r.name || r.tag_name,
      // The marker stays in the notes: an app reading the notes the old way still finds the versionCode.
      notes: body,
      publishedAt: r.published_at ?? "",
      htmlUrl: r.html_url ?? "",
      assets,
    };
  }
  return { schema: MANIFEST_SCHEMA, channel, generatedAt: at.toISOString(), source: "github", minSupportedVersionCode: minSupported, editions };
}

/** The releases whose SHA256SUMS.txt is needed (the ones a manifest will point at). */
/** Releases whose SHA256SUMS.txt is needed: the picks, skipping releases already known to be incomplete. */
export function neededTags(releases: GhRelease[], sumsByTag: Map<string, Map<string, string>> = new Map()): GhRelease[] {
  const set = new Map<string, GhRelease>();
  for (const c of ["stable", "beta"] as Channel[]) for (const e of ["phone", "tv"] as Edition[]) {
    const r = pick(releases, c, e, (x) => isComplete(x, sumsByTag.get(x.tag_name)));
    if (r && !sumsByTag.has(r.tag_name)) set.set(r.tag_name, r);
  }
  return [...set.values()];
}

export async function etagOf(body: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(body));
  return `"${[...new Uint8Array(d)].slice(0, 12).map((b) => b.toString(16).padStart(2, "0")).join("")}"`;
}

/** GitHub's rate-limit answer → seconds to wait (Retry-After, else X-RateLimit-Reset), capped at one hour. */
export function retryAfterS(h: Headers, nowS: number): number {
  const ra = Number(h.get("retry-after"));
  if (Number.isFinite(ra) && ra > 0) return Math.min(ra, 3600);
  const reset = Number(h.get("x-ratelimit-reset"));
  if (Number.isFinite(reset) && reset > nowS) return Math.min(reset - nowS, 3600);
  return 300;
}
