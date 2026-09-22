import { WebSocketServer } from 'ws'
import { config } from './config.js'
import { userFromToken } from './middleware.js'
import { AppError, toPublicUser } from './repo.js'
import { iceServersFor } from './ice.js'
import { pushCallCancelled, pushIncomingCall } from './push.js'
import {
  activeCallIdsFor,
  answerCall,
  callSnapshot,
  expireRingingCalls,
  leaveCall,
  recordStats,
  rejectCall,
  startCall,
} from './calls.js'

// Um usuario pode ter mais de um socket vivo (celular antigo que nao fechou direito,
// app reaberto antes do TCP morrer). Guardamos todos e falamos com todos.
const sockets = new Map()

export function onlineUserIds() {
  return [...sockets.keys()]
}

function track(userId, ws) {
  if (!sockets.has(userId)) sockets.set(userId, new Set())
  sockets.get(userId).add(ws)
}

function untrack(userId, ws) {
  const set = sockets.get(userId)
  if (!set) return
  set.delete(ws)
  if (!set.size) sockets.delete(userId)
}

function send(ws, type, payload = {}) {
  if (ws.readyState !== ws.OPEN) return false
  ws.send(JSON.stringify({ type, ...payload }))
  return true
}

function sendToUser(userId, type, payload = {}) {
  const set = sockets.get(userId)
  if (!set || !set.size) return false
  let delivered = false
  for (const ws of set) delivered = send(ws, type, payload) || delivered
  return delivered
}

function broadcastCall(snapshot, extra = {}) {
  if (!snapshot) return
  for (const p of snapshot.participants) {
    sendToUser(p.userId, 'call.state', { call: snapshot, mediaPlan: mediaPlanFor(snapshot, p.userId), ...extra })
  }
}

// Camada de midia atras de uma interface. Hoje o modo mesh: cada participante
// negocia direto com cada outro, o que aguenta ate o limite configurado.
// Trocar por um SFU e implementar outro ramo aqui, sem tocar no resto.
function mediaPlanFor(snapshot, userId) {
  if (config.mediaMode === 'sfu') {
    return { mode: 'sfu', room: snapshot.id, note: 'adaptador de SFU ainda nao ligado' }
  }
  const peers = snapshot.participants
    .filter((p) => p.userId !== userId && ['ringing', 'joined'].includes(p.state))
    .map((p) => ({
      userId: p.userId,
      displayName: p.displayName,
      state: p.state,
      // regra fixa contra glare: quem tem id menor faz a oferta
      shouldOffer: userId < p.userId,
    }))
  return { mode: 'mesh', peers }
}

function participantIds(snapshot) {
  return snapshot ? snapshot.participants.map((p) => p.userId) : []
}

async function fanOutRinging(snapshot, initiator) {
  for (const p of snapshot.participants) {
    if (p.state !== 'ringing') continue
    const live = sendToUser(p.userId, 'call.incoming', {
      call: snapshot,
      from: { id: initiator.id, displayName: initiator.display_name, username: initiator.username },
      mediaPlan: mediaPlanFor(snapshot, p.userId),
    })
    // Sem socket vivo o unico caminho ate o aparelho e o push de prioridade alta.
    // Com socket vivo mandamos assim mesmo: o app pode estar prestes a ser morto pelo sistema.
    pushIncomingCall(p.userId, {
      callId: snapshot.id,
      kind: snapshot.kind,
      fromName: initiator.display_name,
      fromId: initiator.id,
    }).catch((err) => console.error('[push] falhou:', err.message))
    if (!live) console.log(`[call ${snapshot.id}] ${p.username} offline, so push`)
  }
}

function notifyCancelled(before, after) {
  if (!before || !after || after.state !== 'ended') return
  const wasRinging = new Set(before.participants.filter((p) => p.state === 'ringing').map((p) => p.userId))
  for (const userId of wasRinging) {
    pushCallCancelled(userId, { callId: after.id }).catch(() => {})
  }
}

const HANDLERS = {
  'call.start': async (ctx, msg) => {
    const snapshot = startCall({
      initiatorId: ctx.user.id,
      calleeIds: msg.targets,
      kind: msg.kind === 'group' ? 'group' : 'direct',
      topic: msg.topic ?? null,
      clientEventId: msg.clientEventId ?? null,
    })
    send(ctx.ws, 'call.state', {
      call: snapshot,
      mediaPlan: mediaPlanFor(snapshot, ctx.user.id),
      iceServers: iceServersFor(ctx.user.id),
      requestId: msg.requestId,
    })
    await fanOutRinging(snapshot, ctx.user)
  },

  'call.answer': (ctx, msg) => {
    const snapshot = answerCall({ callId: msg.callId, userId: ctx.user.id, clientEventId: msg.clientEventId ?? null })
    send(ctx.ws, 'ice.servers', { iceServers: iceServersFor(ctx.user.id) })
    broadcastCall(snapshot)
  },

  'call.reject': (ctx, msg) => {
    const before = callSnapshot(msg.callId)
    const snapshot = rejectCall({
      callId: msg.callId,
      userId: ctx.user.id,
      reason: msg.reason === 'busy' ? 'busy' : 'rejected',
      clientEventId: msg.clientEventId ?? null,
    })
    broadcastCall(snapshot)
    notifyCancelled(before, snapshot)
  },

  'call.hangup': (ctx, msg) => {
    const before = callSnapshot(msg.callId)
    const snapshot = leaveCall({ callId: msg.callId, userId: ctx.user.id, clientEventId: msg.clientEventId ?? null })
    broadcastCall(snapshot)
    notifyCancelled(before, snapshot)
  },

  // Repasse puro de SDP e ICE. O servidor nao le nem guarda o conteudo,
  // so confere que os dois lados estao na mesma chamada.
  signal: (ctx, msg) => {
    const snapshot = callSnapshot(msg.callId)
    if (!snapshot) throw new AppError(404, 'call_not_found', 'Chamada nao encontrada.')
    const ids = participantIds(snapshot)
    const to = Number(msg.to)
    if (!ids.includes(ctx.user.id) || !ids.includes(to)) {
      throw new AppError(403, 'not_in_call', 'Repasse recusado.')
    }
    if (snapshot.state === 'ended') throw new AppError(409, 'call_ended', 'Esta chamada ja terminou.')
    sendToUser(to, 'signal', { callId: msg.callId, from: ctx.user.id, signal: msg.signal })
  },

  stats: (ctx, msg) => {
    const snapshot = callSnapshot(msg.callId)
    if (!snapshot || !participantIds(snapshot).includes(ctx.user.id)) return
    recordStats({ callId: msg.callId, userId: ctx.user.id, ...(msg.sample ?? {}) })
  },

  // Reconciliacao: o app pergunta em que pe estao as chamadas dele depois de
  // voltar de uma queda de rede, em vez de confiar no que tinha em memoria.
  sync: (ctx) => {
    const calls = activeCallIdsFor(ctx.user.id).map(callSnapshot).filter(Boolean)
    send(ctx.ws, 'sync', {
      calls: calls.map((call) => ({ call, mediaPlan: mediaPlanFor(call, ctx.user.id) })),
    })
  },

  ping: (ctx, msg) => {
    send(ctx.ws, 'pong', { at: Date.now(), requestId: msg.requestId })
  },
}

export function initSignaling(server) {
  const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 256 * 1024 })

  wss.on('connection', async (ws, req) => {
    const url = new URL(req.url, 'http://localhost')
    const user = userFromToken(url.searchParams.get('token') || '')
    if (!user) {
      send(ws, 'error', { error: 'unauthorized', message: 'Token invalido.' })
      ws.close(4001, 'unauthorized')
      return
    }

    const ctx = { ws, user }
    ws.isAlive = true
    ws.userId = user.id
    track(user.id, ws)

    send(ws, 'hello', {
      user: toPublicUser(user),
      iceServers: iceServersFor(user.id),
      limits: { maxGroupParticipants: config.maxGroupParticipants, ringTimeoutSeconds: config.ringTimeoutSeconds },
      activeCalls: activeCallIdsFor(user.id).map(callSnapshot).filter(Boolean),
    })

    ws.on('pong', () => {
      ws.isAlive = true
    })

    ws.on('message', async (raw) => {
      let msg
      try {
        msg = JSON.parse(raw.toString())
      } catch {
        send(ws, 'error', { error: 'bad_json', message: 'Mensagem invalida.' })
        return
      }
      const handler = HANDLERS[msg?.type]
      if (!handler) {
        send(ws, 'error', { error: 'unknown_type', message: `Tipo desconhecido: ${msg?.type}`, requestId: msg?.requestId })
        return
      }
      try {
        await handler(ctx, msg)
      } catch (err) {
        if (err instanceof AppError) {
          send(ws, 'error', { error: err.code, message: err.message, requestId: msg.requestId, callId: msg.callId })
        } else {
          console.error('[ws] erro:', err)
          send(ws, 'error', { error: 'internal_error', message: 'Erro interno.', requestId: msg.requestId })
        }
      }
    })

    ws.on('close', () => {
      untrack(user.id, ws)
    })

    ws.on('error', () => {
      untrack(user.id, ws)
    })
  })

  // Socket morto sem FIN e comum em rede movel. O ping periodico e quem descobre.
  const heartbeat = setInterval(() => {
    for (const ws of wss.clients) {
      if (ws.isAlive === false) {
        ws.terminate()
        continue
      }
      ws.isAlive = false
      try {
        ws.ping()
      } catch {
        ws.terminate()
      }
    }
  }, 30_000)

  const sweeper = setInterval(() => {
    try {
      for (const snapshot of expireRingingCalls()) {
        broadcastCall(snapshot, { reason: 'timeout' })
        for (const p of snapshot.participants) {
          if (p.state === 'missed') pushCallCancelled(p.userId, { callId: snapshot.id }).catch(() => {})
        }
      }
    } catch (err) {
      console.error('[sweeper] falhou:', err.message)
    }
  }, 5_000)

  wss.on('close', () => {
    clearInterval(heartbeat)
    clearInterval(sweeper)
  })

  return wss
}
