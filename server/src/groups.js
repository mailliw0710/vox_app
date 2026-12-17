import { db, nowIso } from './db.js'
import { AppError, findUserById } from './repo.js'
import { hashPassword } from './crypto.js'
import { activeRoomCall, callSnapshot, endRoomCall } from './calls.js'

// Grupos sao salas de voz abertas: todo mundo ve a lista e qualquer um entra.
// Criar, qualquer pessoa cria. Apagar, so quem criou ou a administracao.
// A sala pode ganhar uma senha, que so quem criou ou a administracao define.

const MAX_NAME = 40
const MIN_PASSWORD = 4
const MAX_PASSWORD = 64

function liveOf(groupId) {
  const callId = activeRoomCall(groupId)
  const call = callId ? callSnapshot(callId) : null
  if (!call) return null
  const inside = call.participants.filter((p) => p.state === 'joined')
  return {
    callId: call.id,
    count: inside.length,
    participants: inside.map((p) => ({ userId: p.userId, displayName: p.displayName, avatarVersion: p.avatarVersion })),
  }
}

function toPublicGroup(row, viewer) {
  // Quem criou o grupo ou e da administracao gerencia a sala: apaga e define
  // a senha. A senha em si nunca sai daqui, so o fato de existir ou nao.
  const manages = Boolean(viewer && (viewer.is_admin === 1 || viewer.id === row.created_by))
  return {
    id: row.id,
    name: row.name,
    createdAt: row.created_at,
    createdBy: row.created_by ? { id: row.created_by, displayName: row.creator_name } : null,
    canDelete: manages,
    canSetPassword: manages,
    hasPassword: Boolean(row.password_hash),
    live: liveOf(row.id),
  }
}

// Grupo com gente dentro aparece primeiro; o resto em ordem alfabetica.
export function listGroups(viewer) {
  return db
    .prepare(
      `SELECT g.*, u.display_name AS creator_name
       FROM groups g LEFT JOIN users u ON u.id = g.created_by
       ORDER BY g.name COLLATE NOCASE`
    )
    .all()
    .map((row) => toPublicGroup(row, viewer))
    .sort((a, b) => (b.live?.count ?? 0) - (a.live?.count ?? 0))
}

export function getGroup(groupId, viewer) {
  const row = db
    .prepare(
      `SELECT g.*, u.display_name AS creator_name
       FROM groups g LEFT JOIN users u ON u.id = g.created_by WHERE g.id = ?`
    )
    .get(groupId)
  return row ? toPublicGroup(row, viewer) : null
}

export function createGroup(userId, rawName) {
  const name = String(rawName ?? '').trim().replace(/\s+/g, ' ')
  if (!name || name.length > MAX_NAME) {
    throw new AppError(400, 'group_name_invalid', `O nome do grupo precisa ter de 1 a ${MAX_NAME} caracteres.`)
  }
  if (db.prepare('SELECT 1 FROM groups WHERE name = ?').get(name)) {
    throw new AppError(409, 'group_name_taken', 'Ja existe um grupo com esse nome.')
  }
  const info = db.prepare('INSERT INTO groups (name, created_by, created_at) VALUES (?, ?, ?)').run(name, userId, nowIso())
  return getGroup(Number(info.lastInsertRowid), findUserById(userId))
}

// Definir, trocar ou tirar a senha da sala. So quem criou o grupo ou a
// administracao pode. Senha vazia ou nula deixa a sala aberta de novo. A sala
// que ja esta acontecendo nao e derrubada: a senha vale para quem entrar daqui
// em diante.
export function setGroupPassword(groupId, actor, rawPassword) {
  const group = db.prepare('SELECT * FROM groups WHERE id = ?').get(groupId)
  if (!group) throw new AppError(404, 'group_not_found', 'Este grupo nao existe mais.')
  if (actor.is_admin !== 1 && actor.id !== group.created_by) {
    throw new AppError(403, 'group_not_owner', 'So quem criou o grupo ou a administracao pode mudar a senha.')
  }

  const password = rawPassword == null ? '' : String(rawPassword)
  if (password === '') {
    db.prepare('UPDATE groups SET password_hash = NULL, password_salt = NULL WHERE id = ?').run(groupId)
  } else {
    if (password.length < MIN_PASSWORD || password.length > MAX_PASSWORD) {
      throw new AppError(400, 'room_password_invalid', `A senha da sala precisa ter de ${MIN_PASSWORD} a ${MAX_PASSWORD} caracteres.`)
    }
    const { hash, salt } = hashPassword(password)
    db.prepare('UPDATE groups SET password_hash = ?, password_salt = ? WHERE id = ?').run(hash, salt, groupId)
  }
  return getGroup(groupId, actor)
}

// Devolve a chamada encerrada, se tinha gente dentro, para avisar quem estava.
export function deleteGroup(groupId, actor) {
  const group = db.prepare('SELECT * FROM groups WHERE id = ?').get(groupId)
  if (!group) throw new AppError(404, 'group_not_found', 'Este grupo nao existe mais.')
  if (actor.is_admin !== 1 && actor.id !== group.created_by) {
    throw new AppError(403, 'group_not_owner', 'So quem criou o grupo ou a administracao pode apagar.')
  }
  const callId = activeRoomCall(groupId)
  const ended = callId ? endRoomCall(callId, 'group_deleted') : null
  // A chamada fica no historico com o nome do grupo em topic.
  db.prepare('DELETE FROM groups WHERE id = ?').run(groupId)
  return { deleted: { id: group.id, name: group.name }, endedCall: ended }
}
