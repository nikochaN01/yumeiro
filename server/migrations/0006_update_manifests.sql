-- Updater task: the cached Stable/Beta update manifests (one row per channel). Built from GitHub Releases by the
-- Worker (cron every 10 min, the release workflow's refresh call, or the first request). Run once:
-- npx wrangler d1 execute yumeiro --remote --file=migrations/0006_update_manifests.sql
CREATE TABLE IF NOT EXISTS update_manifests (
  channel    TEXT PRIMARY KEY,
  body       TEXT NOT NULL,
  etag       TEXT NOT NULL,
  gh_etag    TEXT,
  checked_at INTEGER NOT NULL,
  retry_at   INTEGER NOT NULL DEFAULT 0
);
