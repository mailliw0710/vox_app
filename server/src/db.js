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

-- Nao tem e-mail no cadastro, entao "esqueci a senha" vira um pedido que a
-- administracao atende no painel, gerando uma senha provisoria.
CREATE TABLE IF NOT EXISTS password_resets (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  requested_at TEXT NOT NULL,
  resolved_at  TEXT,
  resolved_by  INTEGER REFERENCES users(id) ON DELETE SET NULL
);
CREATE INDEX IF NOT EXISTS idx_resets_pending ON password_resets(resolved_at);

-- Grupo e uma sala de voz aberta: todo mundo ve, qualquer um entra, e a
-- chamada da sala fica em calls com kind = 'room' e group_id apontando aqui.
-- So quem criou ou a administracao apaga.
CREATE TABLE IF NOT EXISTS groups (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  name       TEXT NOT NULL COLLATE NOCASE UNIQUE,
  created_by INTEGER REFERENCES users(id) ON DELETE SET NULL,
  created_at TEXT NOT NULL
);

-- Pedido de contato, como pedido de amizade: so vira contato (dos dois lados)
-- quando quem recebeu aceita. Recusar ou cancelar apaga o pedido.
CREATE TABLE IF NOT EXISTS contact_requests (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  from_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  to_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at TEXT NOT NULL,
  UNIQUE (from_id, to_id)
);
CREATE INDEX IF NOT EXISTS idx_requests_to ON contact_requests(to_id);

-- Bloqueio: quem bloqueou nao recebe mais pedido nem ligacao de quem foi
-- bloqueado. Bloquear desfaz o contato e apaga pedidos pendentes entre os dois.
CREATE TABLE IF NOT EXISTS blocks (
  blocker_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  blocked_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at TEXT NOT NULL,
  PRIMARY KEY (blocker_id, blocked_id)
);

-- Foto de perfil pequena, ja recortada pelo app. Fica no proprio banco para o
-- servico continuar escrevendo so em /var/lib/voz.
CREATE TABLE IF NOT EXISTS avatars (
  user_id    INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  mime       TEXT NOT NULL,
  data       BLOB NOT NULL,
  updated_at TEXT NOT NULL
);
`

// CREATE TABLE IF NOT EXISTS nao mexe em tabela que ja existe, entao coluna
// nova em banco de producao entra por aqui.
const COLUMNS = [
  ['users', 'must_change_password', 'INTEGER NOT NULL DEFAULT 0'],
  ['users', 'token_version', 'INTEGER NOT NULL DEFAULT 0'],
  ['users', 'avatar_version', 'INTEGER'],
  ['calls', 'group_id', 'INTEGER'],
  ['call_participants', 'muted', 'INTEGER NOT NULL DEFAULT 0'],
  // Senha opcional da sala de grupo. Nulo = sala aberta, como sempre foi.
  ['groups', 'password_hash', 'TEXT'],
  ['groups', 'password_salt', 'TEXT'],
]

function migrate(handle) {
  for (const [table, column, type] of COLUMNS) {
    const exists = handle.prepare(`PRAGMA table_info(${table})`).all().some((c) => c.name === column)
    if (!exists) handle.exec(`ALTER TABLE ${table} ADD COLUMN ${column} ${type}`)
  }
}

function open(dbPath) {
  if (dbPath !== ':memory:') {
    fs.mkdirSync(path.dirname(path.resolve(dbPath)), { recursive: true })
  }
  const handle = new DatabaseSync(dbPath)
  handle.exec(SCHEMA)
  migrate(handle)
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
