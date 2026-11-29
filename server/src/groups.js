import { db, nowIso } from './db.js'
import { AppError, findUserById } from './repo.js'
import { activeRoomCall, callSnapshot, endRoomCall } from './calls.js'

// Grupos sao salas de voz abertas: todo mundo ve a lista e qualquer um entra.
// Criar, qualquer pessoa cria. Apagar, so quem criou ou a administracao.

const MAX_NAME = 40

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
  return {
    id: row.id,
    name: row.name,
    createdAt: row.created_at,
    createdBy: row.created_by ? { id: row.created_by, displayName: row.creator_name } : null,
    canDelete: Boolean(viewer && (viewer.is_admin === 1 || viewer.id === row.created_by)),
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
