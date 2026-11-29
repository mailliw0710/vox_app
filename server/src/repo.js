import { db, nowIso, tx } from './db.js'
import { generateInviteCode, generateTempPassword, hashPassword, normalizeInviteCode, verifyPassword } from './crypto.js'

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
    mustChangePassword: row.must_change_password === 1,
    avatarVersion: row.avatar_version ?? null,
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
              u.must_change_password, u.avatar_version,
              i.code AS invite_code, i.label AS invite_label,
              (SELECT COUNT(*) FROM devices d WHERE d.user_id = u.id) AS device_count,
              (SELECT MAX(r.requested_at) FROM password_resets r
                WHERE r.user_id = u.id AND r.resolved_at IS NULL) AS reset_requested_at
       FROM users u
       LEFT JOIN invite_codes i ON i.id = u.invite_code_id
       ORDER BY u.created_at DESC`
    )
    .all()
    .map((row) => ({
      ...toPublicUser(row),
      inviteCode: row.invite_code,
      inviteLabel: row.invite_label,
      deviceCount: row.device_count,
      resetRequestedAt: row.reset_requested_at,
    }))
}

export function setUserDisabled(userId, disabled) {
  const user = findUserById(userId)
  if (!user) throw new AppError(404, 'user_not_found', 'Usuario nao encontrado.')
  db.prepare('UPDATE users SET disabled_at = ? WHERE id = ?').run(disabled ? nowIso() : null, userId)
  return toPublicUser(findUserById(userId))
}

// Apagar de vez. A administracao pode apagar qualquer conta, com ou sem
// historico. calls.initiator_id nao aceita nulo, entao as chamadas que a pessoa
// comecou saem junto; se alguma ainda estiver em andamento com outras pessoas,
// ela passa para um dos participantes, para a chamada dos outros nao cair.
// Tirar a pessoa das chamadas ao vivo e fechar o socket fica com quem chama
// (signaling.evictUser), antes daqui.
export function deleteUser(userId, { actorId = null } = {}) {
  const user = findUserById(userId)
  if (!user) throw new AppError(404, 'user_not_found', 'Usuario nao encontrado.')

  if (actorId != null && Number(actorId) === Number(userId)) {
    throw new AppError(409, 'nao_pode_excluir_a_si', 'Nao da para excluir a propria conta.')
  }

  if (user.is_admin) {
    const admins = db.prepare('SELECT COUNT(*) AS n FROM users WHERE is_admin = 1').get().n
    if (admins <= 1) {
      throw new AppError(409, 'ultimo_admin', 'Esta e a unica conta de administracao. Crie outra antes de excluir.')
    }
  }

  return tx(() => {
    const live = db
      .prepare("SELECT id FROM calls WHERE initiator_id = ? AND state <> 'ended'")
      .all(userId)
    for (const { id } of live) {
      const heir = db
        .prepare(
          `SELECT user_id FROM call_participants
            WHERE call_id = ? AND user_id <> ? AND state IN ('joined', 'ringing')
            ORDER BY state = 'joined' DESC, joined_at LIMIT 1`
        )
        .get(id, userId)
      if (heir) db.prepare('UPDATE calls SET initiator_id = ? WHERE id = ?').run(heir.user_id, id)
    }
    // O resto do que ela comecou sai, com eventos, amostras e participantes.
    const removedCalls = db.prepare('DELETE FROM calls WHERE initiator_id = ?').run(userId).changes

    // users e invite_codes se apontam: o usuario guarda invite_code_id e o
    // convite guarda used_by. Apagar qualquer um dos dois primeiro esbarra na
    // chave estrangeira do outro, entao a ligacao e desfeita antes.
    db.prepare('UPDATE users SET invite_code_id = NULL WHERE id = ?').run(userId)
    // O convite gasto morre junto: o codigo era de uso unico e a pessoa saiu.
    db.prepare('DELETE FROM invite_codes WHERE used_by = ?').run(userId)
    // Convites que ela criou continuam valendo, so perdem o autor.
    db.prepare('UPDATE invite_codes SET created_by = NULL WHERE created_by = ?').run(userId)
    // devices, contacts e call_participants saem por ON DELETE CASCADE.
    db.prepare('DELETE FROM users WHERE id = ?').run(userId)
    return { id: Number(userId), username: user.username, removedCalls }
  })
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
  validatePassword(password)
}

function validatePassword(password) {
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

// ---------------------------------------------------------------- senha

// Sem e-mail, o pedido so avisa a administracao. A resposta e a mesma exista
// ou nao o usuario, para a tela nao servir de consulta de quem tem conta.
export function requestPasswordReset(username) {
  const user = findUserByUsername(username)
  if (!user || user.disabled_at) return
  const pending = db
    .prepare('SELECT 1 FROM password_resets WHERE user_id = ? AND resolved_at IS NULL')
    .get(user.id)
  if (pending) return
  db.prepare('INSERT INTO password_resets (user_id, requested_at) VALUES (?, ?)').run(user.id, nowIso())
}

// A administracao gera uma senha provisoria e passa para a pessoa por fora.
// Subir token_version derruba as sessoes abertas com a senha antiga, e o app
// pede uma senha nova logo no primeiro acesso.
export function resetPassword(userId, { actorId = null } = {}) {
  const user = findUserById(userId)
  if (!user) throw new AppError(404, 'user_not_found', 'Usuario nao encontrado.')
  if (actorId != null && Number(actorId) === Number(userId)) {
    throw new AppError(409, 'nao_pode_redefinir_a_si', 'Para trocar a propria senha, use a troca de senha no app.')
  }
  const tempPassword = generateTempPassword()
  const { hash, salt } = hashPassword(tempPassword)
  const now = nowIso()
  tx(() => {
    db.prepare(
      `UPDATE users SET password_hash = ?, password_salt = ?, must_change_password = 1,
                        token_version = token_version + 1
       WHERE id = ?`
    ).run(hash, salt, userId)
    db.prepare('UPDATE password_resets SET resolved_at = ?, resolved_by = ? WHERE user_id = ? AND resolved_at IS NULL')
      .run(now, actorId, userId)
  })
  return { user: toPublicUser(findUserById(userId)), tempPassword }
}

export function changePassword(userId, currentPassword, newPassword) {
  const user = findUserById(userId)
  if (!user) throw new AppError(404, 'user_not_found', 'Usuario nao encontrado.')
  if (!verifyPassword(String(currentPassword ?? ''), user.password_hash, user.password_salt)) {
    throw new AppError(401, 'invalid_credentials', 'A senha atual esta incorreta.')
  }
  validatePassword(newPassword)
  if (newPassword === currentPassword) {
    throw new AppError(400, 'same_password', 'A senha nova precisa ser diferente da atual.')
  }
  const { hash, salt } = hashPassword(newPassword)
  tx(() => {
    db.prepare(
      `UPDATE users SET password_hash = ?, password_salt = ?, must_change_password = 0,
                        token_version = token_version + 1
       WHERE id = ?`
    ).run(hash, salt, userId)
    // Trocou a senha por conta propria: o pedido de "esqueci" que estava
    // aberto no painel ja nao precisa de resposta.
    db.prepare('UPDATE password_resets SET resolved_at = ?, resolved_by = ? WHERE user_id = ? AND resolved_at IS NULL')
      .run(nowIso(), userId, userId)
  })
  return findUserById(userId)
}

export function pendingResetCount() {
  return db.prepare('SELECT COUNT(DISTINCT user_id) AS n FROM password_resets WHERE resolved_at IS NULL').get().n
}

// ---------------------------------------------------------------- foto

// So formatos que qualquer Android abre. O tipo e conferido pelos primeiros
// bytes, nao pelo cabecalho que o cliente manda.
const IMAGE_SIGNATURES = [
  ['image/jpeg', (b) => b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff],
  ['image/png', (b) => b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47],
  ['image/webp', (b) => b.subarray(0, 4).toString('latin1') === 'RIFF' && b.subarray(8, 12).toString('latin1') === 'WEBP'],
]

export const MAX_AVATAR_BYTES = 512 * 1024

export function setAvatar(userId, data) {
  if (!Buffer.isBuffer(data) || data.length < 12) {
    throw new AppError(400, 'avatar_invalido', 'Envie a imagem no corpo da requisicao.')
  }
  if (data.length > MAX_AVATAR_BYTES) {
    throw new AppError(413, 'avatar_grande', 'A foto passou do tamanho maximo.')
  }
  const mime = IMAGE_SIGNATURES.find(([, matches]) => matches(data))?.[0]
  if (!mime) throw new AppError(415, 'avatar_formato', 'A foto precisa ser JPEG, PNG ou WebP.')
  // A versao entra no cache do app: mudou a foto, muda a versao.
  const version = Date.now()
  tx(() => {
    db.prepare(
      `INSERT INTO avatars (user_id, mime, data, updated_at) VALUES (?, ?, ?, ?)
       ON CONFLICT(user_id) DO UPDATE SET mime = excluded.mime, data = excluded.data, updated_at = excluded.updated_at`
    ).run(userId, mime, data, nowIso())
    db.prepare('UPDATE users SET avatar_version = ? WHERE id = ?').run(version, userId)
  })
  return toPublicUser(findUserById(userId))
}

export function deleteAvatar(userId) {
  tx(() => {
    db.prepare('DELETE FROM avatars WHERE user_id = ?').run(userId)
    db.prepare('UPDATE users SET avatar_version = NULL WHERE id = ?').run(userId)
  })
  return toPublicUser(findUserById(userId))
}

export function getAvatar(userId) {
  const row = db.prepare('SELECT mime, data FROM avatars WHERE user_id = ?').get(userId)
  return row ? { mime: row.mime, data: Buffer.from(row.data) } : null
}

// ---------------------------------------------------------------- convites

// Um codigo por pessoa. Nome repetido dentro da mesma lista vira um convite so,
// e nome que ja tem convite disponivel e recusado inteiro, sem gravar nada: a
// lista chega de um textarea, e clicar duas vezes em "Gerar convites" era o
// suficiente para a mesma pessoa aparecer com dois codigos validos.
// Reemitir continua possivel depois que o anterior for usado, cancelado ou expirar.
export function createInvites({ count = 1, labels = [], note = null, expiresAt = null, createdBy = null }) {
  const names = []
  const seen = new Set()
  for (const raw of Array.isArray(labels) ? labels : []) {
    const label = String(raw ?? '').trim()
    if (!label) continue
    const key = label.toLowerCase()
    if (seen.has(key)) continue
    seen.add(key)
    names.push(label)
  }

  const duplicated = names.filter((label) =>
    db
      .prepare(
        `SELECT 1 FROM invite_codes
          WHERE label <> '' AND lower(label) = lower(?)
            AND used_at IS NULL AND revoked_at IS NULL
            AND (expires_at IS NULL OR expires_at > ?)`
      )
      .get(label, nowIso())
  )
  if (duplicated.length) {
    throw new AppError(
      409,
      'invite_label_duplicada',
      `Ja existe convite disponivel para: ${duplicated.join(', ')}.`
    )
  }

  const total = names.length || Math.max(1, Math.min(200, Number(count) || 1))
  return tx(() => {
    const created = []
    const insert = db.prepare(
      `INSERT INTO invite_codes (code, label, note, created_by, created_at, expires_at)
       VALUES (?, ?, ?, ?, ?, ?)`
    )
    for (let i = 0; i < total; i += 1) {
      const label = String(names[i] ?? '').trim()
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

// Tirar da lista convite que ja nao serve: usado, cancelado ou expirado.
// Convite ainda disponivel precisa ser cancelado antes, para ninguem apagar
// por engano um codigo que alguem ainda vai usar. Apagar um convite usado nao
// mexe na conta que nasceu dele: a pessoa continua entrando normalmente.
export function deleteInvite(id) {
  const row = db.prepare('SELECT * FROM invite_codes WHERE id = ?').get(id)
  if (!row) throw new AppError(404, 'invite_not_found', 'Convite nao encontrado.')
  if (inviteStatus(row) === 'disponivel') {
    throw new AppError(409, 'invite_still_available', 'Este convite ainda vale. Cancele antes de remover.')
  }
  return tx(() => {
    // users.invite_code_id aponta para o convite; a ligacao sai antes.
    db.prepare('UPDATE users SET invite_code_id = NULL WHERE invite_code_id = ?').run(id)
    db.prepare('DELETE FROM invite_codes WHERE id = ?').run(id)
    return { id: row.id, code: row.code }
  })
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
      `SELECT c.contact_id AS id, c.alias, u.username, u.display_name, u.disabled_at, u.avatar_version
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
      avatarVersion: row.avatar_version ?? null,
    }))
}

// Contato agora e dos dois lados: um aceita o pedido do outro e cada um
// aparece na lista do outro.
function linkContacts(a, b) {
  const insert = db.prepare(
    `INSERT INTO contacts (owner_id, contact_id, created_at) VALUES (?, ?, ?)
     ON CONFLICT(owner_id, contact_id) DO NOTHING`
  )
  insert.run(a, b, nowIso())
  insert.run(b, a, nowIso())
}

// Mandar pedido de contato. Se a outra pessoa ja tinha mandado um para mim,
// os dois querem: vira contato na hora, sem precisar aceitar de novo.
export function requestContact(fromId, username) {
  const target = findUserByUsername(username)
  if (!target) throw new AppError(404, 'user_not_found', 'Nao existe ninguem com esse usuario.')
  if (target.id === fromId) throw new AppError(400, 'self_contact', 'Nao da para adicionar voce mesmo.')
  if (target.disabled_at) throw new AppError(403, 'user_disabled', 'O acesso dessa pessoa foi desativado.')
  if (isBlocked(fromId, target.id)) {
    throw new AppError(409, 'you_blocked', `Voce bloqueou ${target.display_name}. Desbloqueie no seu perfil para mandar pedido.`)
  }
  // Quem foi bloqueado nao fica sabendo: recebe a mesma recusa de um usuario
  // que nao aceita pedidos, sem citar bloqueio.
  if (isBlocked(target.id, fromId)) {
    throw new AppError(403, 'request_refused', 'Nao foi possivel mandar o pedido para esta pessoa.')
  }
  if (isContact(fromId, target.id) && isContact(target.id, fromId)) {
    throw new AppError(409, 'already_contact', `${target.display_name} ja esta na sua lista.`)
  }
  return tx(() => {
    const reverse = db.prepare('SELECT id FROM contact_requests WHERE from_id = ? AND to_id = ?').get(target.id, fromId)
    if (reverse) {
      linkContacts(fromId, target.id)
      db.prepare('DELETE FROM contact_requests WHERE id = ?').run(reverse.id)
      return { status: 'accepted', user: toPublicUser(target) }
    }
    const existing = db.prepare('SELECT id FROM contact_requests WHERE from_id = ? AND to_id = ?').get(fromId, target.id)
    if (existing) throw new AppError(409, 'request_pending', `Voce ja mandou um pedido para ${target.display_name}.`)
    db.prepare('INSERT INTO contact_requests (from_id, to_id, created_at) VALUES (?, ?, ?)').run(fromId, target.id, nowIso())
    return { status: 'pending', user: toPublicUser(target) }
  })
}

function requestPerson(row, prefix) {
  return {
    id: row[`${prefix}_id`],
    username: row[`${prefix}_username`],
    displayName: row[`${prefix}_name`],
    avatarVersion: row[`${prefix}_avatar`] ?? null,
  }
}

export function listContactRequests(userId) {
  const rows = db
    .prepare(
      `SELECT r.id, r.created_at, r.from_id, r.to_id,
              f.username AS from_username, f.display_name AS from_name, f.avatar_version AS from_avatar,
              t.username AS to_username, t.display_name AS to_name, t.avatar_version AS to_avatar
       FROM contact_requests r
       JOIN users f ON f.id = r.from_id
       JOIN users t ON t.id = r.to_id
       WHERE r.to_id = ? OR r.from_id = ?
       ORDER BY r.created_at DESC`
    )
    .all(userId, userId)
  return {
    incoming: rows.filter((r) => r.to_id === userId).map((r) => ({ id: r.id, createdAt: r.created_at, user: requestPerson(r, 'from') })),
    outgoing: rows.filter((r) => r.from_id === userId).map((r) => ({ id: r.id, createdAt: r.created_at, user: requestPerson(r, 'to') })),
  }
}

// Aceitar ou recusar e so de quem recebeu o pedido.
export function respondContactRequest(requestId, userId, accept) {
  const row = db.prepare('SELECT * FROM contact_requests WHERE id = ?').get(requestId)
  if (!row || row.to_id !== userId) throw new AppError(404, 'request_not_found', 'Este pedido nao existe mais.')
  return tx(() => {
    if (accept) linkContacts(row.from_id, row.to_id)
    db.prepare('DELETE FROM contact_requests WHERE id = ?').run(requestId)
    return { fromId: row.from_id, toId: row.to_id, accepted: accept }
  })
}

// Cancelar e so de quem mandou.
export function cancelContactRequest(requestId, userId) {
  const row = db.prepare('SELECT * FROM contact_requests WHERE id = ?').get(requestId)
  if (!row || row.from_id !== userId) throw new AppError(404, 'request_not_found', 'Este pedido nao existe mais.')
  db.prepare('DELETE FROM contact_requests WHERE id = ?').run(requestId)
  return { fromId: row.from_id, toId: row.to_id }
}

export function pendingRequestCount(userId) {
  return db.prepare('SELECT COUNT(*) AS n FROM contact_requests WHERE to_id = ?').get(userId).n
}

// ---------------------------------------------------------------- bloqueio

export function isBlocked(blockerId, blockedId) {
  return Boolean(db.prepare('SELECT 1 FROM blocks WHERE blocker_id = ? AND blocked_id = ?').get(blockerId, blockedId))
}

// Bloquear: desfaz o contato dos dois lados e apaga pedidos entre os dois.
export function blockUser(blockerId, blockedId) {
  const target = findUserById(blockedId)
  if (!target) throw new AppError(404, 'user_not_found', 'Usuario nao encontrado.')
  if (target.id === blockerId) throw new AppError(400, 'self_block', 'Nao da para bloquear voce mesmo.')
  return tx(() => {
    removeContact(blockerId, blockedId)
    db.prepare('DELETE FROM contact_requests WHERE (from_id = ? AND to_id = ?) OR (from_id = ? AND to_id = ?)')
      .run(blockerId, blockedId, blockedId, blockerId)
    db.prepare('INSERT INTO blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING')
      .run(blockerId, blockedId, nowIso())
    return toPublicUser(target)
  })
}

export function unblockUser(blockerId, blockedId) {
  db.prepare('DELETE FROM blocks WHERE blocker_id = ? AND blocked_id = ?').run(blockerId, blockedId)
}

export function listBlocked(blockerId) {
  return db
    .prepare(
      `SELECT u.id, u.username, u.display_name, u.avatar_version, b.created_at
       FROM blocks b JOIN users u ON u.id = b.blocked_id
       WHERE b.blocker_id = ? ORDER BY b.created_at DESC`
    )
    .all(blockerId)
    .map((r) => ({ id: r.id, username: r.username, displayName: r.display_name, avatarVersion: r.avatar_version ?? null, blockedAt: r.created_at }))
}

// Tirar da lista tira dos dois lados, como desfazer uma amizade.
export function removeContact(ownerId, contactId) {
  db.prepare('DELETE FROM contacts WHERE (owner_id = ? AND contact_id = ?) OR (owner_id = ? AND contact_id = ?)')
    .run(ownerId, contactId, contactId, ownerId)
}

export function isContact(ownerId, contactId) {
  return Boolean(db.prepare('SELECT 1 FROM contacts WHERE owner_id = ? AND contact_id = ?').get(ownerId, contactId))
}
