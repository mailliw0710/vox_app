import crypto from 'node:crypto'
import { db, nowIso, tx } from './db.js'
import { AppError, findUserById, isContact } from './repo.js'
import { config } from './config.js'

// A chamada e uma maquina de estados persistida. Nada de "chamada viva so na memoria":
// se o processo cair no meio, o estado continua no banco e o app reconcilia ao reconectar.
const CALL_TRANSITIONS = {
  ringing: new Set(['answered', 'ended']),
  answered: new Set(['ended']),
  ended: new Set(),
}

const PARTICIPANT_STATES = new Set(['ringing', 'joined', 'left', 'rejected', 'missed'])

function loadCall(callId) {
  return db.prepare('SELECT * FROM calls WHERE id = ?').get(callId) ?? null
}

function loadParticipants(callId) {
  return db
    .prepare(
      `SELECT p.*, u.username, u.display_name
       FROM call_participants p JOIN users u ON u.id = p.user_id
       WHERE p.call_id = ? ORDER BY p.invited_at`
    )
    .all(callId)
}

export function callSnapshot(callId) {
  const call = loadCall(callId)
  if (!call) return null
  return {
    id: call.id,
    kind: call.kind,
    state: call.state,
    initiatorId: call.initiator_id,
    topic: call.topic,
    createdAt: call.created_at,
    answeredAt: call.answered_at,
    endedAt: call.ended_at,
    endReason: call.end_reason,
    participants: loadParticipants(callId).map((p) => ({
      userId: p.user_id,
      username: p.username,
      displayName: p.display_name,
      state: p.state,
      joinedAt: p.joined_at,
      leftAt: p.left_at,
    })),
  }
}

function nextSeq(callId) {
  const row = db.prepare('SELECT COALESCE(MAX(seq), 0) AS s FROM call_events WHERE call_id = ?').get(callId)
  return Number(row.s) + 1
}

// Retorna false quando o evento ja foi gravado antes (reenvio do app).
function recordEvent(callId, type, actorId, payload, clientEventId) {
  try {
    db.prepare(
      `INSERT INTO call_events (call_id, seq, type, actor_id, client_event_id, payload, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`
    ).run(callId, nextSeq(callId), type, actorId, clientEventId ?? null, payload ? JSON.stringify(payload) : null, nowIso())
    return true
  } catch (err) {
    if (String(err?.message || '').includes('UNIQUE')) return false
    throw err
  }
}

function setCallState(callId, from, to, reason = null) {
  if (from === to) return false
  if (!CALL_TRANSITIONS[from]?.has(to)) {
    throw new AppError(409, 'invalid_transition', `Transicao de chamada invalida: ${from} para ${to}.`)
  }
  const stamps = {
    answered: 'answered_at',
    ended: 'ended_at',
  }
  const column = stamps[to]
  if (column) {
    db.prepare(`UPDATE calls SET state = ?, ${column} = ?, end_reason = COALESCE(?, end_reason) WHERE id = ?`)
      .run(to, nowIso(), reason, callId)
  } else {
    db.prepare('UPDATE calls SET state = ? WHERE id = ?').run(to, callId)
  }
  return true
}

function setParticipantState(callId, userId, state) {
  if (!PARTICIPANT_STATES.has(state)) throw new AppError(400, 'invalid_state', 'Estado de participante invalido.')
  const column = state === 'joined' ? 'joined_at' : ['left', 'rejected', 'missed'].includes(state) ? 'left_at' : null
  if (column) {
    db.prepare(`UPDATE call_participants SET state = ?, ${column} = COALESCE(${column}, ?) WHERE call_id = ? AND user_id = ?`)
      .run(state, nowIso(), callId, userId)
  } else {
    db.prepare('UPDATE call_participants SET state = ? WHERE call_id = ? AND user_id = ?').run(state, callId, userId)
  }
}

function joinedCount(callId) {
  const row = db
    .prepare("SELECT COUNT(*) AS n FROM call_participants WHERE call_id = ? AND state = 'joined'")
    .get(callId)
  return Number(row.n)
}

function pendingCount(callId) {
  const row = db
    .prepare("SELECT COUNT(*) AS n FROM call_participants WHERE call_id = ? AND state IN ('ringing', 'joined')")
    .get(callId)
  return Number(row.n)
}

export function startCall({ initiatorId, calleeIds, kind = 'direct', topic = null, clientEventId = null }) {
  const initiator = findUserById(initiatorId)
  if (!initiator || initiator.disabled_at) throw new AppError(403, 'user_disabled', 'Acesso desativado.')

  const targets = [...new Set((calleeIds ?? []).map(Number).filter((id) => Number.isInteger(id) && id !== initiatorId))]
  if (!targets.length) throw new AppError(400, 'no_callee', 'Escolha pelo menos uma pessoa para ligar.')
  if (kind === 'direct' && targets.length !== 1) {
    throw new AppError(400, 'direct_needs_one', 'Ligacao individual aceita uma pessoa so.')
  }
  const total = targets.length + 1
  if (kind === 'group' && total > config.maxGroupParticipants) {
    throw new AppError(
      400,
      'group_too_large',
      `Esta configuracao aguenta ${config.maxGroupParticipants} pessoas na mesma chamada.`
    )
  }

  for (const id of targets) {
    const target = findUserById(id)
    if (!target) throw new AppError(404, 'user_not_found', 'Contato nao encontrado.')
    if (target.disabled_at) throw new AppError(403, 'callee_disabled', `${target.display_name} esta com o acesso desativado.`)
    // lista fechada: so liga para quem voce adicionou
    if (!isContact(initiatorId, id)) {
      throw new AppError(403, 'not_a_contact', 'Voce so pode ligar para quem esta na sua lista.')
    }
  }

  return tx(() => {
    const existing = clientEventId
      ? db.prepare("SELECT call_id FROM call_events WHERE client_event_id = ? AND type = 'call.started'").get(clientEventId)
      : null
    if (existing) return callSnapshot(existing.call_id)

    const callId = crypto.randomUUID()
    db.prepare('INSERT INTO calls (id, kind, state, initiator_id, topic, created_at) VALUES (?, ?, ?, ?, ?, ?)')
      .run(callId, kind, 'ringing', initiatorId, topic, nowIso())

    const insertParticipant = db.prepare(
      'INSERT INTO call_participants (call_id, user_id, state, invited_at, joined_at) VALUES (?, ?, ?, ?, ?)'
    )
    insertParticipant.run(callId, initiatorId, 'joined', nowIso(), nowIso())
    for (const id of targets) insertParticipant.run(callId, id, 'ringing', nowIso(), null)

    recordEvent(callId, 'call.started', initiatorId, { kind, targets }, clientEventId)
    return callSnapshot(callId)
  })
}

export function answerCall({ callId, userId, clientEventId = null }) {
  return tx(() => {
    const call = requireParticipation(callId, userId)
    if (call.state === 'ended') throw new AppError(409, 'call_ended', 'Esta chamada ja terminou.')

    const fresh = recordEvent(callId, 'call.answered', userId, null, clientEventId)
    if (!fresh) return callSnapshot(callId)

    setParticipantState(callId, userId, 'joined')
    if (call.state === 'ringing') setCallState(callId, 'ringing', 'answered')
    return callSnapshot(callId)
  })
}

export function rejectCall({ callId, userId, reason = 'rejected', clientEventId = null }) {
  return tx(() => {
    const call = requireParticipation(callId, userId)
    if (call.state === 'ended') return callSnapshot(callId)

    const fresh = recordEvent(callId, 'call.rejected', userId, { reason }, clientEventId)
    if (!fresh) return callSnapshot(callId)

    setParticipantState(callId, userId, reason === 'timeout' ? 'missed' : 'rejected')
    if (pendingCount(callId) <= 1) {
      setCallState(callId, call.state, 'ended', reason)
    }
    return callSnapshot(callId)
  })
}

export function leaveCall({ callId, userId, reason = 'hangup', clientEventId = null }) {
  return tx(() => {
    const call = requireParticipation(callId, userId)
    if (call.state === 'ended') return callSnapshot(callId)

    const fresh = recordEvent(callId, 'call.left', userId, { reason }, clientEventId)
    if (!fresh) return callSnapshot(callId)

    setParticipantState(callId, userId, 'left')

    const isDirect = call.kind === 'direct'
    const initiatorLeftWhileRinging = call.state === 'ringing' && call.initiator_id === userId
    if (isDirect || initiatorLeftWhileRinging || joinedCount(callId) < 2) {
      for (const p of loadParticipants(callId)) {
        if (p.state === 'ringing') setParticipantState(callId, p.user_id, 'missed')
        else if (p.state === 'joined') setParticipantState(callId, p.user_id, 'left')
      }
      setCallState(callId, call.state, 'ended', initiatorLeftWhileRinging ? 'cancelled' : reason)
    }
    return callSnapshot(callId)
  })
}

// Varredura de chamadas tocando ha tempo demais. Sem isso sobra chamada
// fantasma tocando do lado de quem ja desligou.
export function expireRingingCalls(timeoutSeconds = config.ringTimeoutSeconds) {
  const cutoff = new Date(Date.now() - timeoutSeconds * 1000).toISOString()
  const stale = db.prepare("SELECT id FROM calls WHERE state = 'ringing' AND created_at < ?").all(cutoff)
  const expired = []
  for (const { id } of stale) {
    expired.push(
      tx(() => {
        const call = loadCall(id)
        if (!call || call.state !== 'ringing') return callSnapshot(id)
        recordEvent(id, 'call.timeout', null, { timeoutSeconds }, null)
        for (const p of loadParticipants(id)) {
          if (p.state === 'ringing') setParticipantState(id, p.user_id, 'missed')
          else if (p.state === 'joined') setParticipantState(id, p.user_id, 'left')
        }
        setCallState(id, 'ringing', 'ended', 'timeout')
        return callSnapshot(id)
      })
    )
  }
  return expired
}

function requireParticipation(callId, userId) {
  const call = loadCall(callId)
  if (!call) throw new AppError(404, 'call_not_found', 'Chamada nao encontrada.')
  const seat = db.prepare('SELECT 1 FROM call_participants WHERE call_id = ? AND user_id = ?').get(callId, userId)
  if (!seat) throw new AppError(403, 'not_in_call', 'Voce nao faz parte desta chamada.')
  return call
}

export function activeCallIdsFor(userId) {
  return db
    .prepare(
      `SELECT c.id FROM calls c JOIN call_participants p ON p.call_id = c.id
       WHERE p.user_id = ? AND c.state IN ('ringing', 'answered')`
    )
    .all(userId)
    .map((r) => r.id)
}

export function callHistory({ userId = null, limit = 50, offset = 0 } = {}) {
  const rows = userId
    ? db
        .prepare(
          `SELECT DISTINCT c.* FROM calls c JOIN call_participants p ON p.call_id = c.id
           WHERE p.user_id = ? ORDER BY c.created_at DESC LIMIT ? OFFSET ?`
        )
        .all(userId, limit, offset)
    : db.prepare('SELECT * FROM calls ORDER BY created_at DESC LIMIT ? OFFSET ?').all(limit, offset)
  return rows.map((row) => callSnapshot(row.id))
}

export function callEvents(callId) {
  return db
    .prepare('SELECT seq, type, actor_id, payload, created_at FROM call_events WHERE call_id = ? ORDER BY seq')
    .all(callId)
    .map((row) => ({
      seq: row.seq,
      type: row.type,
      actorId: row.actor_id,
      payload: row.payload ? JSON.parse(row.payload) : null,
      at: row.created_at,
    }))
}

export function recordStats({ callId, userId, rttMs, jitterMs, packetLossPct, audioLevel, network, relayed }) {
  db.prepare(
    `INSERT INTO call_stats (call_id, user_id, at, rtt_ms, jitter_ms, packet_loss_pct, audio_level, network, relayed)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`
  ).run(
    callId,
    userId,
    nowIso(),
    numOrNull(rttMs),
    numOrNull(jitterMs),
    numOrNull(packetLossPct),
    numOrNull(audioLevel),
    network ?? null,
    relayed ? 1 : 0
  )
}

export function statsSummary(callId) {
  const row = db
    .prepare(
      `SELECT COUNT(*) AS samples, AVG(rtt_ms) AS rtt, AVG(jitter_ms) AS jitter,
              AVG(packet_loss_pct) AS loss, MAX(relayed) AS relayed
       FROM call_stats WHERE call_id = ?`
    )
    .get(callId)
  if (!row || !row.samples) return null
  return {
    samples: row.samples,
    avgRttMs: round(row.rtt),
    avgJitterMs: round(row.jitter),
    avgPacketLossPct: round(row.loss),
    usedRelay: row.relayed === 1,
  }
}

function numOrNull(v) {
  const n = Number(v)
  return Number.isFinite(n) ? n : null
}

function round(v) {
  return v === null || v === undefined ? null : Math.round(Number(v) * 100) / 100
}
