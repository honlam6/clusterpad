CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY,
  version TEXT,
  version_code INTEGER DEFAULT 0,
  first_seen INTEGER NOT NULL,
  last_seen INTEGER NOT NULL,
  pings INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS idx_installs_last_seen ON installs(last_seen);
