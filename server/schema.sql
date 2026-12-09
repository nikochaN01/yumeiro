-- Yumeiro Cloud (D1). Only what push needs: a device's push endpoint and the AniList ids it follows.
-- No accounts, no names, no IP addresses, no watch history.
CREATE TABLE IF NOT EXISTS devices (
  id         TEXT PRIMARY KEY,          -- random, given to the app at registration
  token_hash TEXT NOT NULL,             -- SHA-256 of the device's secret token
  endpoint   TEXT NOT NULL UNIQUE,      -- UnifiedPush endpoint (https)
  follows_v  TEXT NOT NULL DEFAULT '',  -- hash of the follow list, so unchanged lists aren't rewritten
  created    INTEGER NOT NULL,
  seen       INTEGER NOT NULL           -- last check-in (unix s); devices silent 45 days are deleted
);
CREATE TABLE IF NOT EXISTS follows (
  media_id  INTEGER NOT NULL,           -- AniList media id
  device_id TEXT NOT NULL,
  PRIMARY KEY (media_id, device_id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS follows_device ON follows(device_id);
CREATE TABLE IF NOT EXISTS state (k TEXT PRIMARY KEY, v TEXT NOT NULL);
-- Next airing time per show (shared, not per device). Phones report it from AniList when they check in;
-- the server can't ask AniList itself (AniList blocks Cloudflare Workers). After an episode fires the
-- time moves on a week; `rolls` counts those guesses and stops after 2 without a fresh report.
CREATE TABLE IF NOT EXISTS airing (
  media_id INTEGER PRIMARY KEY,         -- AniList media id
  at       INTEGER NOT NULL,            -- unix s of the next episode
  rolls    INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS airing_at ON airing(at);
-- Instant notices (Firebase Cloud Messaging). One row per phone with Instant alerts on: its Firebase
-- installation id (FID) so the admin can message one device, and its topics (for counts only —
-- broadcasts go to FCM topics, not through this table). Silent 45 days → deleted with the rest.
CREATE TABLE IF NOT EXISTS fcm_devices (
  id          TEXT PRIMARY KEY,         -- random, given to the app at registration
  token_hash  TEXT NOT NULL,            -- SHA-256 of the device's secret token
  fid         TEXT NOT NULL UNIQUE,     -- Firebase installation id (FCM target)
  topics      TEXT NOT NULL DEFAULT '', -- comma list, e.g. "announcements,maintenance,updates"
  want        TEXT,                     -- NOTIFY-1: topics the switches ask for (null = older app)
  app_version INTEGER NOT NULL DEFAULT 0,
  channel     TEXT NOT NULL DEFAULT 'release', -- release | preview | debug
  follows_v   TEXT NOT NULL DEFAULT '', -- F-AIR: hash of the follow list (migration 0005)
  created     INTEGER NOT NULL,
  seen        INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS fcm_devices_seen ON fcm_devices(seen);
-- F-AIR (ADR-043): the AniList ids a Firebase phone follows, so an aired episode can wake it too.
CREATE TABLE IF NOT EXISTS fcm_follows (
  media_id INTEGER NOT NULL,            -- AniList media id
  fcm_id   TEXT NOT NULL,               -- fcm_devices.id
  PRIMARY KEY (media_id, fcm_id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS fcm_follows_device ON fcm_follows(fcm_id);
CREATE TABLE IF NOT EXISTS airing_pending (
  media_id  INTEGER PRIMARY KEY,
  at        INTEGER NOT NULL,
  device_id TEXT NOT NULL,
  reported  INTEGER NOT NULL
);
-- When each device last replaced its follow list (cooldown against write-budget burning).
CREATE TABLE IF NOT EXISTS follow_changes (
  device_id TEXT PRIMARY KEY,
  at        INTEGER NOT NULL
);
-- Updater task: cached Stable/Beta update manifests (see migrations/0006_update_manifests.sql).
CREATE TABLE IF NOT EXISTS update_manifests (
  channel    TEXT PRIMARY KEY,
  body       TEXT NOT NULL,
  etag       TEXT NOT NULL,
  gh_etag    TEXT,
  checked_at INTEGER NOT NULL,
  retry_at   INTEGER NOT NULL DEFAULT 0
);
