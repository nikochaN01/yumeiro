/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
// Updater task: the update manifest (pure builder + the GET / refresh handlers against a real SQLite database).
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import worker, { type Env } from "../src/index.ts";
import { buildManifest, editionAssets, isComplete, parseSums, pick, retryAfterS, type GhRelease } from "../src/updates.ts";

const H = (c: string) => c.repeat(64);
const asset = (name: string, digest: string | null, size = 100) => ({
  name, size, url: `https://api.github.com/repos/siamform/yumeiro/releases/assets/${name.length}`,
  browser_download_url: `https://github.com/siamform/yumeiro/releases/download/TAG/${name}`, digest: digest ? `sha256:${digest}` : null,
});
const rel = (tag: string, code: number | null, assets: ReturnType<typeof asset>[], prerelease = false): GhRelease => ({
  tag_name: tag, name: `Yumeiro ${tag}`, body: `Notes for ${tag}${code ? `\n<!-- versionCode: ${code} -->` : ""}`, prerelease,
  published_at: "2026-12-09T00:00:00Z", html_url: `https://github.com/siamform/yumeiro/releases/tag/${tag}`,
  assets: (assets.some((a) => a.name === "SHA256SUMS.txt") ? assets : [...assets, asset("SHA256SUMS.txt", null)])
    .map((a) => ({ ...a, browser_download_url: a.browser_download_url.replace("TAG", tag) })),
});

const STABLE = rel("v2.6.0", 26009000, [
  asset("release-Yumeiro-v2.6.0.apk", H("a")), asset("Yumeiro-v2.6.0-arm64-v8a.apk", H("b")),
  asset("Yumeiro-TV-v2.6.0.tv.apk", H("c")), asset("Yumeiro-TV-v2.6.0-arm64-v8a.tv.apk", null), asset("SHA256SUMS.txt", null),
]);
const BETA = rel("beta-v2.7.0-beta.1", 27000001, [asset("Yumeiro-v2.7.0-beta.1.apk", H("d")), asset("Yumeiro-Beta-bridge-v2.7.0-beta.1.apk", H("e"))], true);
const OLD_BETA = rel("beta-v2.6.0-beta.15", 26000015, [asset("Yumeiro-v2.6.0-beta.15.apk", H("f")), asset("Yumeiro-TV-v2.6.0-beta.15.tv.apk", H("9"))], true);

test("pick: Stable never takes a Beta; Beta takes the highest versionCode of both", () => {
  const list = [BETA, STABLE, OLD_BETA];
  assert.equal(pick(list, "stable", "phone")?.tag_name, "v2.6.0");
  assert.equal(pick(list, "beta", "phone")?.tag_name, "beta-v2.7.0-beta.1");
  // The newest Beta has no TV file: Beta users on TV get the newest release that has one (Stable 2.6.0 > beta.15).
  assert.equal(pick(list, "beta", "tv")?.tag_name, "v2.6.0");
});

test("assets: phone/TV split, ABI, bridge and old-Beta files left out, digest and SHA256SUMS must agree", () => {
  const sums = parseSums(`${H("b")}  Yumeiro-v2.6.0-arm64-v8a.apk\n${H("7")} *Yumeiro-TV-v2.6.0-arm64-v8a.tv.apk\n`);
  const phone = editionAssets(STABLE, "phone", sums);
  assert.deepEqual(phone.map((a) => [a.name, a.abi]), [["release-Yumeiro-v2.6.0.apk", null], ["Yumeiro-v2.6.0-arm64-v8a.apk", "arm64-v8a"]]);
  const tv = editionAssets(STABLE, "tv", sums);
  assert.deepEqual(tv.map((a) => [a.name, a.sha256]), [["Yumeiro-TV-v2.6.0.tv.apk", H("c")], ["Yumeiro-TV-v2.6.0-arm64-v8a.tv.apk", H("7")]]);
  assert.equal(editionAssets(STABLE, "phone", parseSums(`${H("0")}  Yumeiro-v2.6.0-arm64-v8a.apk`)).some((a) => a.abi === "arm64-v8a"), false, "disagreeing hashes drop the file");
  assert.deepEqual(editionAssets(BETA, "phone", new Map()).map((a) => a.name), ["Yumeiro-v2.7.0-beta.1.apk"], "no bridge file");
  const unhashed = rel("v9", 1, [asset("Yumeiro-v9.apk", null)]);
  assert.equal(editionAssets(unhashed, "phone", new Map()).length, 0, "a file without a hash is never offered");
});

test("manifest: mirror URL first, GitHub URL kept as the fallback, versionCode marker kept in the notes", () => {
  const m = buildManifest([STABLE], "stable", new Map(), new Date(0), "https://dl.example/yumeiro/");
  const a = m.editions.phone!.assets[0];
  assert.deepEqual(a.urls, ["https://dl.example/yumeiro/v2.6.0/release-Yumeiro-v2.6.0.apk", "https://github.com/siamform/yumeiro/releases/download/v2.6.0/release-Yumeiro-v2.6.0.apk"]);
  assert.equal(m.editions.phone!.versionCode, 26009000);
  assert.match(m.editions.phone!.notes, /versionCode: 26009000/);
  assert.equal(m.schema, 1);
});

test("retryAfterS: Retry-After, then the rate-limit reset, capped at an hour", () => {
  assert.equal(retryAfterS(new Headers({ "retry-after": "30" }), 1000), 30);
  assert.equal(retryAfterS(new Headers({ "x-ratelimit-reset": "1600" }), 1000), 600);
  assert.equal(retryAfterS(new Headers({ "x-ratelimit-reset": "99999" }), 1000), 3600);
  assert.equal(retryAfterS(new Headers(), 1000), 300);
});

class Stmt {
  args: unknown[] = [];
  constructor(private db: DatabaseSync, readonly sql: string) {}
  bind(...a: unknown[]) { const s = new Stmt(this.db, this.sql); s.args = a; return s; }
  async first<T>() { return (this.db.prepare(this.sql).get(...(this.args as never[])) ?? null) as T | null; }
  async all<T>() { return { results: this.db.prepare(this.sql).all(...(this.args as never[])) as T[] }; }
  async run() { this.db.prepare(this.sql).run(...(this.args as never[])); return { success: true }; }
  runSync() { this.db.prepare(this.sql).run(...(this.args as never[])); }
}
function fakeEnv(): Env {
  const db = new DatabaseSync(":memory:");
  db.exec(readFileSync(new URL("../schema.sql", import.meta.url), "utf8"));
  return {
    DB: {
      prepare: (sql: string) => new Stmt(db, sql),
      batch: async (s: Stmt[]) => { db.exec("BEGIN"); for (const x of s) x.runSync(); db.exec("COMMIT"); return s.map(() => ({ success: true })); },
    },
  } as unknown as Env;
}

/** Fake GitHub: counts release-list calls, answers 304 to a matching ETag, 403 when told to. */
function fakeGitHub(list: GhRelease[]) {
  const st = { calls: 0, etag: '"v1"', limited: false, list, drop: "" };
  const real = globalThis.fetch;
  globalThis.fetch = (async (u: string | URL | Request, init?: RequestInit) => {
    const url = String(u instanceof Request ? u.url : u);
    if (url.includes("/releases?")) {
      st.calls++;
      if (st.limited) return new Response("{}", { status: 403, headers: { "x-ratelimit-reset": String(Math.floor(Date.now() / 1000) + 900) } });
      const inm = new Headers(init?.headers).get("if-none-match");
      if (inm === st.etag) return new Response(null, { status: 304 });
      return new Response(JSON.stringify(st.list), { headers: { etag: st.etag } });
    }
    if (url.endsWith("SHA256SUMS.txt")) {
      // The real file lists every APK of its release; st.drop leaves one out (a release caught mid-upload).
      const r = st.list.find((x) => url.includes(`/download/${x.tag_name}/`));
      const lines = (r?.assets ?? []).filter((a) => a.name.endsWith(".apk") && a.name !== st.drop)
        .map((a) => `${a.digest ? a.digest.slice(7) : H("7")}  ${a.name}`);
      return new Response(lines.join("\n") + "\n");
    }
    throw new Error("unexpected fetch " + url);
  }) as typeof fetch;
  return { st, restore: () => { globalThis.fetch = real; } };
}

const get = (path: string, inm?: string) => new Request("https://api.yumeiro.click" + path, { headers: inm ? { "if-none-match": inm } : {} });

test("GET manifest: first request builds it with ONE GitHub call; later requests and the other channel cost none", async () => {
  const gh = fakeGitHub([BETA, STABLE, OLD_BETA]);
  try {
    const env = fakeEnv();
    const a = await worker.fetch(get("/v1/updates/stable.json"), env);
    assert.equal(a.status, 200);
    assert.match(a.headers.get("cache-control")!, /max-age=120/);
    const m = await a.json() as any;
    assert.equal(m.editions.phone.tag, "v2.6.0");
    assert.equal(m.editions.tv.assets.find((x: any) => x.abi === "arm64-v8a").sha256, H("7"), "hash from SHA256SUMS when GitHub has no digest");
    const b = await worker.fetch(get("/updates/beta.json"), env); // short alias
    assert.equal((await b.json() as any).editions.phone.tag, "beta-v2.7.0-beta.1");
    for (let i = 0; i < 50; i++) await worker.fetch(get("/v1/updates/stable.json"), env);
    assert.equal(gh.st.calls, 1, "100k apps checking do not reach GitHub");
    const etag = a.headers.get("etag")!;
    assert.equal((await worker.fetch(get("/v1/updates/stable.json", etag), env)).status, 304, "unchanged → 304, no body");
  } finally { gh.restore(); }
});

test("refresh: conditional (304 keeps the manifest), at most one GitHub call per 20 s, a new release shows at once", async () => {
  const gh = fakeGitHub([STABLE]);
  try {
    const env = fakeEnv();
    await worker.fetch(get("/v1/updates/stable.json"), env);
    const r1 = await (await worker.fetch(new Request("https://api.yumeiro.click/v1/updates/refresh", { method: "POST" }), env)).json() as any;
    assert.equal(r1.result, "fresh", "a second call inside 20 s does not reach GitHub");
    assert.equal(gh.st.calls, 1);
    const db = (env.DB as any);
    await db.prepare("UPDATE update_manifests SET checked_at = checked_at - 60").run();
    const r2 = await (await worker.fetch(new Request("https://api.yumeiro.click/v1/updates/refresh", { method: "POST" }), env)).json() as any;
    assert.equal(r2.result, "not_modified");
    gh.st.list = [rel("v2.6.1", 26019000, [asset("Yumeiro-v2.6.1.apk", H("1"))]), STABLE]; gh.st.etag = '"v2"';
    await db.prepare("UPDATE update_manifests SET checked_at = checked_at - 60").run();
    const r3 = await (await worker.fetch(new Request("https://api.yumeiro.click/v1/updates/refresh", { method: "POST" }), env)).json() as any;
    assert.equal(r3.result, "updated");
    assert.equal(r3.tags.stable.phone, "v2.6.1");
    assert.equal(r3.tags.stable.tv, "v2.6.0", "TV keeps the newest release that has a TV file");
  } finally { gh.restore(); }
});

test("refresh: a release whose SHA256SUMS.txt doesn't cover all its files is skipped (no partial manifest)", async () => {
  const NEW = rel("v2.6.1", 26019000, [asset("Yumeiro-v2.6.1.apk", H("1")), asset("Yumeiro-v2.6.1-arm64-v8a.apk", H("2"))]);
  const gh = fakeGitHub([NEW, STABLE]);
  gh.st.drop = "Yumeiro-v2.6.1-arm64-v8a.apk";
  try {
    const env = fakeEnv();
    const m = await (await worker.fetch(get("/v1/updates/stable.json"), env)).json() as any;
    assert.equal(m.editions.phone.tag, "v2.6.0", "the previous complete release stays");
    const uploading = rel("v2.6.2", 26029000, [{ ...asset("Yumeiro-v2.6.2.apk", H("3")), state: "new" } as any]);
    assert.equal(pick([uploading, STABLE], "stable", "phone", (x) => isComplete(x))?.tag_name, "v2.6.0", "a file still uploading");
  } finally { gh.restore(); }
});

test("refresh: GitHub 403 parks refreshes until its reset; apps keep getting the last good manifest", async () => {
  const gh = fakeGitHub([STABLE]);
  try {
    const env = fakeEnv();
    await worker.fetch(get("/v1/updates/stable.json"), env);
    gh.st.limited = true;
    const db = (env.DB as any);
    await db.prepare("UPDATE update_manifests SET checked_at = checked_at - 3600").run();
    const r = await worker.fetch(get("/v1/updates/stable.json"), env);
    assert.equal(r.status, 200, "stale but served");
    const calls = gh.st.calls;
    for (let i = 0; i < 10; i++) await worker.fetch(new Request("https://api.yumeiro.click/v1/updates/refresh", { method: "POST" }), env);
    assert.equal(gh.st.calls, calls, "no call to GitHub before its reset time");
  } finally { gh.restore(); }
});

test("refresh with the release workflow's token: goes through while the shared IP is parked; the token is used once, never stored", async () => {
  const gh = fakeGitHub([STABLE]);
  const real = globalThis.fetch; const seen: (string | null)[] = [];
  globalThis.fetch = (async (u: string | URL | Request, init?: RequestInit) => {
    const auth = new Headers(init?.headers).get("authorization");
    if (String(u).includes("/releases?")) { seen.push(auth); if (auth === "Bearer ghs_releaseWorkflowToken1234") { const was = gh.st.limited; gh.st.limited = false; try { return await real(u, init); } finally { gh.st.limited = was; } } }
    return real(u, init);
  }) as typeof fetch;
  try {
    const env = fakeEnv();
    await worker.fetch(get("/v1/updates/stable.json"), env);
    gh.st.limited = true; gh.st.etag = '"v2"';
    const db = (env.DB as any);
    await db.prepare("UPDATE update_manifests SET checked_at = checked_at - 3600").run();
    const post = (h: Record<string, string> = {}) => worker.fetch(new Request("https://api.yumeiro.click/v1/updates/refresh", { method: "POST", headers: h }), env);
    assert.equal(((await (await post()).json()) as any).result, "rate_limited");
    await db.prepare("UPDATE update_manifests SET checked_at = checked_at - 3600").run();
    assert.equal(((await (await post({ "x-github-token": "ghs_releaseWorkflowToken1234" })).json()) as any).result, "updated", "token bypasses the park");
    assert.equal(seen.at(-1), "Bearer ghs_releaseWorkflowToken1234");
    const rows = await db.prepare("SELECT * FROM update_manifests").all();
    assert.ok(!JSON.stringify(rows).includes("ghs_releaseWorkflowToken1234"), "token never stored");
    await db.prepare("UPDATE update_manifests SET checked_at = checked_at - 3600").run();
    await post({ "x-github-token": "bad token; drop table" });
    assert.equal(seen.at(-1), null, "a malformed token isn't forwarded");
  } finally { globalThis.fetch = real; gh.restore(); }
});

test("GET manifest: GitHub unreachable and no copy yet → 503 with Retry-After (the app then uses its GitHub fallback)", async () => {
  const real = globalThis.fetch;
  globalThis.fetch = (async () => new Response("down", { status: 502 })) as typeof fetch;
  try {
    const r = await worker.fetch(get("/v1/updates/beta.json"), fakeEnv());
    assert.equal(r.status, 503);
    assert.equal(r.headers.get("retry-after"), "120");
  } finally { globalThis.fetch = real; }
});
