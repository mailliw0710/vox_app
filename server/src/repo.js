import { db, nowIso, tx } from './db.js'
import { generateInviteCode, hashPassword, normalizeInviteCode, verifyPassword } from './crypto.js'

export class AppError extends Error {
  constructor(status, code, message) {
    super(message)
    this.status = status
    this.code = code
  }
}

export function toPublicUser(row) {
  if (!row) return null
  return {
    id: row.id,
    username: row.username,
    displayName: row.display_name,
    isAdmin: row.is_admin === 1,
    disabled: row.disabled_at !== null && row.disabled_at !== undefined,
    createdAt: row.created_at,
  }
}

// ---------------------------------------------------------------- usuarios

export function findUserById(id) {
  return db.prepare('SELECT * FROM users WHERE id = ?').get(id) ?? null
}

export function findUserByUsername(username) {
  return db.prepare('SELECT * FROM users WHERE username = ?').get(String(username ?? '').trim()) ?? null
}

export function listUsers() {
  return db
    .prepare(
      `SELECT u.id, u.username, u.display_name, u.is_admin, u.disabled_at, u.created_at,
              i.code AS invite_code, i.label AS invite_label,
              (SELECT COUNT(*) FROM devices d WHERE d.user_id = u.id) AS device_count
       FROM users u
       LEFT JOIN invite_codes i ON i.id = u.invite_code_id
       ORDER BY u.created_at DESC`
    )
    .all()
    .map((row) => ({ ...toPublicUser(row), inviteCode: row.invite_code, inviteLabel: row.invite_label, deviceCount: row.device_count }))
}

export function setUserDisabled(userId, disabled) {
  const user = findUserById(userId)
  if (!user) throw new AppError(404, 'user_not_found', 'Usuario nao encontrado.')
  db.prepare('UPDATE users SET disabled_at = ? WHERE id = ?').run(disabled ? nowIso() : null, userId)
  return toPublicUser(findUserById(userId))
}

export function createAdmin({ username, displayName, password }) {
  validateCredentials(username, password)
  const { hash, salt } = hashPassword(password)
  const info = db
    .prepare(
      `INSERT INTO users (username, display_name, password_hash, password_salt, is_admin, created_at)
       VALUES (?, ?, ?, ?, 1, ?)`
    )
    .run(username.trim(), (displayName || username).trim(), hash, salt, nowIso())
  return toPublicUser(findUserById(Number(info.lastInsertRowid)))
}

function validateCredentials(username, password) {
  const name = String(username ?? '').trim()
  if (!/^[a-zA-Z0-9._-]{3,32}$/.test(name)) {
    throw new AppError(400, 'invalid_username', 'Usuario deve ter de 3 a 32 caracteres, sem espaco e sem acento.')
  }
  if (typeof password !== 'string' || password.length < 6) {
    throw new AppError(400, 'weak_password', 'A senha precisa de pelo menos 6 caracteres.')
  }
}

export function authenticate(username, password) {
  const user = findUserByUsername(username)
  if (!user) throw new AppError(401, 'invalid_credentials', 'Usuario ou senha incorretos.')
  if (!verifyPassword(password, user.password_hash, user.password_salt)) {
    throw new AppError(401, 'invalid_credentials', 'Usuario ou senha incorretos.')
  }
  if (user.disabled_at) throw new AppError(403, 'user_disabled', 'Este acesso foi desativado.')
  return user
}

// ---------------------------------------------------------------- convites

export function createInvites({ count = 1, labels = [], note = null, expiresAt = null, createdBy = null }) {
  const total = Math.max(1, Math.min(200, Number(count) || 1))
  return tx(() => {
    const created = []
    const insert = db.prepare(
      `INSERT INTO invite_codes (code, label, note, created_by, created_at, expires_at)
       VALUES (?, ?, ?, ?, ?, ?)`
    )
    for (let i = 0; i < total; i += 1) {
      const label = String(labels[i] ?? '').trim()
      let code = generateInviteCode()
      // colisao e improvavel, mas o UNIQUE e quem manda
      for (let attempt = 0; attempt < 5; attempt += 1) {
        const taken = db.prepare('SELECT 1 FROM invite_codes WHERE code = ?').get(code)
        if (!taken) break
        code = generateInviteCode()
      }
      const info = insert.run(code, label, note, createdBy, nowIso(), expiresAt)
      created.push(getInvite(Number(info.lastInsertRowid)))
    }
    return created
  })
}

export function getInvite(id) {
  const row = db.prepare('SELECT * FROM invite_codes WHERE id = ?').get(id)
  return row ? toPublicInvite(row) : null
}

export function toPublicInvite(row) {
  return {
    id: row.id,
    code: row.code,
    label: row.label,
    note: row.note,
    createdAt: row.created_at,
    expiresAt: row.expires_at,
    revokedAt: row.revoked_at,
    usedAt: row.used_at,
    usedBy: row.used_by,
    status: inviteStatus(row),
  }
}

function inviteStatus(row) {
  if (row.used_at) return 'usado'
  if (row.revoked_at) return 'revogado'
  if (row.expires_at && row.expires_at < nowIso()) return 'expirado'
  return 'disponivel'
}

export function listInvites() {
  return db
    .prepare(
      `SELECT i.*, u.username AS used_by_username
       FROM invite_codes i
       LEFT JOIN users u ON u.id = i.used_by
       ORDER BY i.created_at DESC`
    )
    .all()
    .map((row) => ({ ...toPublicInvite(row), usedByUsername: row.used_by_username }))
}

export function revokeInvite(id) {
  const row = db.prepare('SELECT * FROM invite_codes WHERE id = ?').get(id)
  if (!row) throw new AppError(404, 'invite_not_found', 'Convite nao encontrado.')
  if (row.used_at) throw new AppError(409, 'invite_already_used', 'Este convite ja foi usado. Para tirar o acesso, desative o usuario.')
  db.prepare('UPDATE invite_codes SET revoked_at = ? WHERE id = ?').run(nowIso(), id)
  return getInvite(id)
}

// Cadastro: o codigo e consumido dentro da mesma transacao que cria a conta,
// entao duas pessoas nao conseguem usar o mesmo convite na corrida.
export function redeemInvite({ code, username, displayName, password }) {
  validateCredentials(username, password)
  const normalized = normalizeInviteCode(code)
  return tx(() => {
    const invite = db.prepare('SELECT * FROM invite_codes WHERE code = ?').get(normalized)
    if (!invite) throw new AppError(404, 'invite_not_found', 'Codigo de convite invalido.')
    if (invite.used_at) throw new AppError(409, 'invite_already_used', 'Este codigo ja foi usado.')
    if (invite.revoked_at) throw new AppError(403, 'invite_revoked', 'Este codigo foi cancelado.')
    if (invite.expires_at && invite.expires_at < nowIso()) {
      throw new AppError(403, 'invite_expired', 'Este codigo expirou.')
    }
    if (findUserByUsername(username)) {
      throw new AppError(409, 'username_taken', 'Este nome de usuario ja existe.')
    }

    const { hash, salt } = hashPassword(password)
    const info = db
      .prepare(
        `INSERT INTO users (username, display_name, password_hash, password_salt, is_admin, created_at, invite_code_id)
         VALUES (?, ?, ?, ?, 0, ?, ?)`
      )
      .run(username.trim(), (displayName || invite.label || username).trim(), hash, salt, nowIso(), invite.id)

    const userId = Number(info.lastInsertRowid)
    db.prepare('UPDATE invite_codes SET used_at = ?, used_by = ? WHERE id = ?').run(nowIso(), userId, invite.id)
    return findUserById(userId)
  })
}

// ---------------------------------------------------------------- devices

export function registerDevice({ userId, pushToken, platform = 'android', model = null, appVersion = null }) {
  if (!pushToken) return null
  const existing = db.prepare('SELECT * FROM devices WHERE push_token = ?').get(pushToken)
  if (existing) {
    db.prepare('UPDATE devices SET user_id = ?, platform = ?, model = ?, app_version = ?, last_seen_at = ? WHERE id = ?')
      .run(userId, platform, model, appVersion, nowIso(), existing.id)
    return existing.id
  }
  const info = db
    .prepare(
      `INSERT INTO devices (user_id, push_token, platform, model, app_version, created_at, last_seen_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    )
    .run(userId, pushToken, platform, model, appVersion, nowIso(), nowIso())
  return Number(info.lastInsertRowid)
}

export function removeDevice(pushToken) {
  db.prepare('DELETE FROM devices WHERE push_token = ?').run(pushToken)
}

export function devicesForUser(userId) {
  return db.prepare('SELECT * FROM devices WHERE user_id = ?').all(userId)
}

// ---------------------------------------------------------------- contatos

export function listContacts(ownerId) {
  return db
    .prepare(
      `SELECT c.contact_id AS id, c.alias, u.username, u.display_name, u.disabled_at
       FROM contacts c JOIN users u ON u.id = c.contact_id
       WHERE c.owner_id = ?
       ORDER BY COALESCE(c.alias, u.display_name) COLLATE NOCASE`
    )
    .all(ownerId)
    .map((row) => ({
      id: row.id,
      username: row.username,
      displayName: row.alias || row.display_name,
      disabled: Boolean(row.disabled_at),
    }))
}

export function addContact(ownerId, username, alias = null) {
  const target = findUserByUsername(username)
  if (!target) throw new AppError(404, 'user_not_found', 'Nao existe ninguem com esse usuario.')
  if (target.id === ownerId) throw new AppError(400, 'self_contact', 'Nao da para adicionar voce mesmo.')
  db.prepare(
    `INSERT INTO contacts (owner_id, contact_id, alias, created_at) VALUES (?, ?, ?, ?)
     ON CONFLICT(owner_id, contact_id) DO UPDATE SET alias = excluded.alias`
  ).run(ownerId, target.id, alias, nowIso())
  return toPublicUser(target)
}

export function removeContact(ownerId, contactId) {
  db.prepare('DELETE FROM contacts WHERE owner_id = ? AND contact_id = ?').run(ownerId, contactId)
}

export function isContact(ownerId, contactId) {
  return Boolean(db.prepare('SELECT 1 FROM contacts WHERE owner_id = ? AND contact_id = ?').get(ownerId, contactId))
}
