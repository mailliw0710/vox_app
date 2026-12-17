import crypto from 'node:crypto'
import { db, nowIso, tx } from './db.js'
import { AppError, findUserById, isContact } from './repo.js'
import { verifyPassword } from './crypto.js'
import { config } from './config.js'
import { groupLimit, sfuEnabled } from './livekit.js'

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
      `SELECT p.*, u.username, u.display_name, u.avatar_version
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
    groupId: call.group_id ?? null,
    participants: loadParticipants(callId).map((p) => ({
      userId: p.user_id,
      username: p.username,
      displayName: p.display_name,
      // A tela de chamada mostra a foto de cada um; a versao diz qual baixar.
      avatarVersion: p.avatar_version ?? null,
      // Microfone desligado: todo mundo na chamada ve o icone de mudo.
      muted: p.muted === 1,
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
  if (kind === 'group' && total > groupLimit()) {
    throw new AppError(400, 'group_too_large', `Esta configuracao aguenta ${groupLimit()} pessoas na mesma chamada.`)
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

    // Sala de grupo nao depende de quem abriu: fica viva enquanto tiver alguem.
    if (call.kind === 'room') {
      if (joinedCount(callId) === 0) setCallState(callId, call.state, 'ended', 'empty')
      return callSnapshot(callId)
    }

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

// ---------------------------------------------------------------- salas de grupo

export function activeRoomCall(groupId) {
  return (
    db.prepare("SELECT id FROM calls WHERE group_id = ? AND state <> 'ended' ORDER BY created_at DESC LIMIT 1")
      .get(groupId)?.id ?? null
  )
}

export function activeRoomCalls() {
  return db.prepare("SELECT id FROM calls WHERE kind = 'room' AND state <> 'ended'").all().map((r) => r.id)
}

// Entrar na sala do grupo. Sem ninguem dentro, a chamada nasce aqui mesmo,
// ja atendida: nao existe toque, quem quiser falar entra.
export function joinRoom({ groupId, userId, clientEventId = null, password = null }) {
  const user = findUserById(userId)
  if (!user || user.disabled_at) throw new AppError(403, 'user_disabled', 'Acesso desativado.')
  if (!sfuEnabled()) throw new AppError(503, 'sfu_off', 'As salas de grupo estao desligadas no servidor.')

  return tx(() => {
    const group = db.prepare('SELECT * FROM groups WHERE id = ?').get(groupId)
    if (!group) throw new AppError(404, 'group_not_found', 'Este grupo nao existe mais.')

    if (clientEventId) {
      const seen = db
        .prepare("SELECT call_id FROM call_events WHERE client_event_id = ? AND type = 'call.joined'")
        .get(clientEventId)
      if (seen) return callSnapshot(seen.call_id)
    }

    let callId = activeRoomCall(groupId)

    // Sala protegida por senha: quem nao criou o grupo, nao e da administracao
    // e ainda nao esta dentro precisa dar a senha certa para entrar. Quem ja
    // esta na sala (reconexao, por exemplo) nao e perguntado de novo, e o
    // criador e a administracao, que gerenciam a sala, entram sem senha.
    if (group.password_hash) {
      const seat = callId
        ? db.prepare('SELECT state FROM call_participants WHERE call_id = ? AND user_id = ?').get(callId, userId)
        : null
      const alreadyJoined = seat?.state === 'joined'
      const manages = user.is_admin === 1 || user.id === group.created_by
      if (!alreadyJoined && !manages) {
        if (!password || !verifyPassword(String(password), group.password_hash, group.password_salt)) {
          throw new AppError(403, 'room_password', 'Senha da sala incorreta.')
        }
      }
    }

    if (!callId) {
      callId = crypto.randomUUID()
      db.prepare(
        `INSERT INTO calls (id, kind, state, initiator_id, topic, created_at, answered_at, group_id)
         VALUES (?, 'room', 'answered', ?, ?, ?, ?, ?)`
      ).run(callId, userId, group.name, nowIso(), nowIso(), groupId)
    }

    const seat = db.prepare('SELECT state FROM call_participants WHERE call_id = ? AND user_id = ?').get(callId, userId)
    if (seat?.state !== 'joined') {
      if (joinedCount(callId) >= config.maxGroupParticipants) {
        throw new AppError(409, 'room_full', `Este grupo ja tem ${config.maxGroupParticipants} pessoas na chamada.`)
      }
      if (seat) {
        db.prepare("UPDATE call_participants SET state = 'joined', joined_at = ?, left_at = NULL, muted = 0 WHERE call_id = ? AND user_id = ?")
          .run(nowIso(), callId, userId)
      } else {
        db.prepare("INSERT INTO call_participants (call_id, user_id, state, invited_at, joined_at) VALUES (?, ?, 'joined', ?, ?)")
          .run(callId, userId, nowIso(), nowIso())
      }
    }
    recordEvent(callId, 'call.joined', userId, { groupId }, clientEventId)
    return callSnapshot(callId)
  })
}

// Celular que morreu no meio da sala nao avisa que saiu. A lista de quem esta
// de fato conectado vem do LiveKit; quem entrou ha mais de graceSeconds e nao
// aparece la sai daqui. Devolve null quando nada mudou.
export function dropAbsent(callId, presentIds, graceSeconds = 45) {
  const present = new Set(presentIds.map(Number))
  const cutoff = new Date(Date.now() - graceSeconds * 1000).toISOString()
  return tx(() => {
    const call = loadCall(callId)
    if (!call || call.state === 'ended') return null
    const gone = loadParticipants(callId).filter(
      (p) => p.state === 'joined' && !present.has(p.user_id) && p.joined_at < cutoff
    )
    if (!gone.length) return null
    for (const p of gone) {
      setParticipantState(callId, p.user_id, 'left')
      recordEvent(callId, 'call.left', p.user_id, { reason: 'gone' }, null)
    }
    if (joinedCount(callId) === 0) setCallState(callId, call.state, 'ended', 'empty')
    return { snapshot: callSnapshot(callId), removed: gone.map((p) => p.user_id) }
  })
}

// Grupo apagado com gente dentro: a chamada acaba para todo mundo.
export function endRoomCall(callId, reason) {
  return tx(() => {
    const call = loadCall(callId)
    if (!call || call.state === 'ended') return null
    for (const p of loadParticipants(callId)) {
      if (p.state === 'joined') setParticipantState(callId, p.user_id, 'left')
    }
    recordEvent(callId, 'call.ended', null, { reason }, null)
    setCallState(callId, call.state, 'ended', reason)
    return callSnapshot(callId)
  })
}

// O app avisa quando liga ou desliga o microfone; a chamada inteira fica sabendo.
export function setMuted({ callId, userId, muted }) {
  requireParticipation(callId, userId)
  db.prepare('UPDATE call_participants SET muted = ? WHERE call_id = ? AND user_id = ?').run(muted ? 1 : 0, callId, userId)
  return callSnapshot(callId)
}

// ---------------------------------------------------------------- historico

// Limpar o historico: so chamadas encerradas. Chamada em andamento fica, para
// ninguem cair no meio da conversa. Eventos e amostras saem por cascata.
export function clearCallHistory() {
  return db.prepare("DELETE FROM calls WHERE state = 'ended'").run().changes
}

export function deleteCall(callId) {
  const call = loadCall(callId)
  if (!call) throw new AppError(404, 'call_not_found', 'Chamada nao encontrada.')
  if (call.state !== 'ended') {
    throw new AppError(409, 'call_active', 'Esta chamada ainda esta em andamento.')
  }
  db.prepare('DELETE FROM calls WHERE id = ?').run(callId)
  return { id: callId }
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

// Convite que continua tocando numa chamada que outro ja atendeu. O relogio da
// varredura acima nao alcanca estes: a chamada saiu de 'ringing' quando o
// primeiro atendeu, e a cadeira ficava tocando para sempre. Cadeira parada em
// 'ringing' nao recebe oferta de midia de ninguem, entao ela tem de sair.
export function expireRingingParticipants(timeoutSeconds = config.ringTimeoutSeconds) {
  const cutoff = new Date(Date.now() - timeoutSeconds * 1000).toISOString()
  const stale = db
    .prepare(
      `SELECT DISTINCT p.call_id AS id FROM call_participants p JOIN calls c ON c.id = p.call_id
       WHERE c.state = 'answered' AND p.state = 'ringing' AND p.invited_at < ?`
    )
    .all(cutoff)

  const results = []
  for (const { id } of stale) {
    const result = tx(() => {
      const call = loadCall(id)
      if (!call || call.state !== 'answered') return null
      const missed = loadParticipants(id).filter((p) => p.state === 'ringing' && p.invited_at < cutoff)
      if (!missed.length) return null
      for (const p of missed) {
        setParticipantState(id, p.user_id, 'missed')
        recordEvent(id, 'call.timeout', p.user_id, { timeoutSeconds }, null)
      }
      // Sala de grupo fica viva com uma pessoa so; chamada normal, nao.
      if (call.kind !== 'room' && joinedCount(id) < 2) setCallState(id, call.state, 'ended', 'timeout')
      return { snapshot: callSnapshot(id), missed: missed.map((p) => p.user_id) }
    })
    if (result) results.push(result)
  }
  return results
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
