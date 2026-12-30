CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY,
  version TEXT,
  version_code INTEGER DEFAULT 0,
  first_seen INTEGER NOT NULL,
  last_seen INTEGER NOT NULL,
  pings INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS idx_installs_last_seen ON installs(last_seen);

-- v6.0 incremental migration (run once on existing production D1 databases):
ALTER TABLE installs ADD COLUMN style TEXT DEFAULT '';
ALTER TABLE installs ADD COLUMN fw TEXT DEFAULT '';

CREATE TABLE IF NOT EXISTS daily_pings (
  day TEXT NOT NULL,
  install_id TEXT NOT NULL,
  version TEXT,
  style TEXT,
  fw TEXT,
  PRIMARY KEY (day, install_id)
);
CREATE INDEX IF NOT EXISTS idx_daily_pings_day ON daily_pings(day);
