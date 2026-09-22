import fs from 'node:fs'
import path from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import { config } from './config.js'

const SCHEMA = `
PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS users (
  id             INTEGER PRIMARY KEY AUTOINCREMENT,
  username       TEXT NOT NULL COLLATE NOCASE UNIQUE,
  display_name   TEXT NOT NULL,
  password_hash  TEXT NOT NULL,
  password_salt  TEXT NOT NULL,
  is_admin       INTEGER NOT NULL DEFAULT 0,
  disabled_at    TEXT,
  created_at     TEXT NOT NULL,
  invite_code_id INTEGER REFERENCES invite_codes(id)
);

-- Um convite por pessoa: cada codigo serve uma vez so e fica amarrado
-- a conta que nasceu dele. Revogar antes do uso bloqueia o cadastro,
-- depois do uso a acao e desativar o usuario.
CREATE TABLE IF NOT EXISTS invite_codes (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  code       TEXT NOT NULL COLLATE NOCASE UNIQUE,
  label      TEXT NOT NULL DEFAULT '',
  note       TEXT,
  created_by INTEGER REFERENCES users(id),
  created_at TEXT NOT NULL,
  expires_at TEXT,
  revoked_at TEXT,
  used_at    TEXT,
  used_by    INTEGER REFERENCES users(id)
);

CREATE TABLE IF NOT EXISTS devices (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  push_token   TEXT NOT NULL UNIQUE,
  platform     TEXT NOT NULL DEFAULT 'android',
  model        TEXT,
  app_version  TEXT,
  created_at   TEXT NOT NULL,
  last_seen_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_devices_user ON devices(user_id);

CREATE TABLE IF NOT EXISTS contacts (
  owner_id   INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  contact_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  alias      TEXT,
  created_at TEXT NOT NULL,
  PRIMARY KEY (owner_id, contact_id)
);

CREATE TABLE IF NOT EXISTS calls (
  id           TEXT PRIMARY KEY,
  kind         TEXT NOT NULL,
  state        TEXT NOT NULL,
  initiator_id INTEGER NOT NULL REFERENCES users(id),
  topic        TEXT,
  created_at   TEXT NOT NULL,
  answered_at  TEXT,
  ended_at     TEXT,
  end_reason   TEXT
);
CREATE INDEX IF NOT EXISTS idx_calls_state ON calls(state);
CREATE INDEX IF NOT EXISTS idx_calls_created ON calls(created_at DESC);

CREATE TABLE IF NOT EXISTS call_participants (
  call_id    TEXT NOT NULL REFERENCES calls(id) ON DELETE CASCADE,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  state      TEXT NOT NULL,
  invited_at TEXT NOT NULL,
  joined_at  TEXT,
  left_at    TEXT,
  PRIMARY KEY (call_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_participants_user ON call_participants(user_id);

-- Historico auditavel. Toda transicao de estado vira uma linha aqui,
-- e client_event_id e o que torna a acao idempotente: reenvio nao duplica.
CREATE TABLE IF NOT EXISTS call_events (
  id              INTEGER PRIMARY KEY AUTOINCREMENT,
  call_id         TEXT NOT NULL REFERENCES calls(id) ON DELETE CASCADE,
  seq             INTEGER NOT NULL,
  type            TEXT NOT NULL,
  actor_id        INTEGER,
  client_event_id TEXT,
  payload         TEXT,
  created_at      TEXT NOT NULL,
  UNIQUE (call_id, seq),
  UNIQUE (call_id, client_event_id)
);

CREATE TABLE IF NOT EXISTS call_stats (
  id              INTEGER PRIMARY KEY AUTOINCREMENT,
  call_id         TEXT NOT NULL REFERENCES calls(id) ON DELETE CASCADE,
  user_id         INTEGER NOT NULL,
  at              TEXT NOT NULL,
  rtt_ms          REAL,
  jitter_ms       REAL,
  packet_loss_pct REAL,
  audio_level     REAL,
  network         TEXT,
  relayed         INTEGER
);
CREATE INDEX IF NOT EXISTS idx_stats_call ON call_stats(call_id);
`

function open(dbPath) {
  if (dbPath !== ':memory:') {
    fs.mkdirSync(path.dirname(path.resolve(dbPath)), { recursive: true })
  }
  const handle = new DatabaseSync(dbPath)
  handle.exec(SCHEMA)
  return handle
}

export const db = open(config.dbPath)

export function nowIso() {
  return new Date().toISOString()
}

export function tx(fn) {
  db.exec('BEGIN IMMEDIATE')
  try {
    const result = fn()
    db.exec('COMMIT')
    return result
  } catch (err) {
    try {
      db.exec('ROLLBACK')
    } catch {
      // rollback de transacao ja encerrada nao interessa
    }
    throw err
  }
}
