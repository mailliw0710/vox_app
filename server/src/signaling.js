import { WebSocketServer } from 'ws'
import { config } from './config.js'
import { userFromToken } from './middleware.js'
import { AppError, toPublicUser } from './repo.js'
import { iceServersFor } from './ice.js'
import { closeRoom, groupLimit, livekitJoinToken, removeFromRoom, roomMembers, usesSfu } from './livekit.js'
import { pushCallCancelled, pushIncomingCall } from './push.js'
import {
  activeCallIdsFor,
  activeRoomCalls,
  answerCall,
  dropAbsent,
  joinRoom,
  setMuted,
  callSnapshot,
  expireRingingCalls,
  expireRingingParticipants,
  leaveCall,
  recordStats,
  rejectCall,
  startCall,
} from './calls.js'

// Um usuario pode ter mais de um socket vivo (celular antigo que nao fechou direito,
// app reaberto antes do TCP morrer). Guardamos todos e falamos com todos.
const sockets = new Map()

// Inclui quem acabou de cair e ainda esta no tempo de espera para reconectar.
export function onlineUserIds() {
  return [...new Set([...sockets.keys(), ...offlineTimers.keys()])]
}

function track(userId, ws) {
  const cameOnline = !sockets.has(userId)
  if (cameOnline) sockets.set(userId, new Set())
  sockets.get(userId).add(ws)
  if (cameOnline) broadcastPresence(userId, true)
}

function untrack(userId, ws) {
  const set = sockets.get(userId)
  if (!set) return
  set.delete(ws)
  if (!set.size) {
    sockets.delete(userId)
    broadcastPresence(userId, false)
  }
}

// Presenca: quem esta com o app conectado. Vai para todo mundo online, que
// mostra a bolinha verde na lista. Em rede movel o socket cai e volta o tempo
// todo, entao o aviso de "saiu" espera um pouco antes de sair: se a pessoa
// reconectar nesse meio tempo, ninguem ve a bolinha piscar.
const offlineTimers = new Map()

function broadcastPresence(userId, online) {
  clearTimeout(offlineTimers.get(userId))
  offlineTimers.delete(userId)
  const announce = () => {
    offlineTimers.delete(userId)
    for (const set of sockets.values()) {
      for (const ws of set) send(ws, 'presence', { userId, online })
    }
  }
  if (online) announce()
  else offlineTimers.set(userId, setTimeout(announce, config.presenceGraceMs))
}

// Tira a pessoa de tudo na hora: sai das chamadas ao vivo (os outros recebem
// o estado novo) e os sockets fecham como sessao invalida. Usado ao desativar
// e ao excluir a conta.
export function evictUser(userId) {
  let touchedRooms = false
  for (const callId of activeCallIdsFor(userId)) {
    try {
      const before = callSnapshot(callId)
      const snapshot = leaveCall({ callId, userId, reason: 'removed' })
      broadcastCall(snapshot)
      notifyCancelled(before, snapshot)
      syncRoom(snapshot, userId)
      if (snapshot?.kind === 'room') touchedRooms = true
    } catch (err) {
      console.error('[admin] tirar da chamada:', err.message)
    }
  }
  for (const ws of sockets.get(userId) ?? []) {
    send(ws, 'error', { error: 'unauthorized', message: 'Acesso encerrado.' })
    ws.close(4001, 'unauthorized')
  }
  if (touchedRooms) notifyGroupsChanged()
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

// Lista de grupos mudou (criado, apagado, alguem entrou ou saiu). O app
// recarrega pela API; aqui so vai o aviso, para todo mundo que esta online.
export function notifyGroupsChanged() {
  for (const set of sockets.values()) {
    for (const ws of set) send(ws, 'groups.changed')
  }
}

// Lista de contatos ou de pedidos mudou para estas pessoas: o app recarrega.
export function notifyContactsChanged(userIds) {
  for (const id of new Set(userIds)) sendToUser(id, 'contacts.changed')
}

// Usado quando a chamada termina fora do socket, como ao apagar o grupo.
export function announceCallEnded(snapshot, reason) {
  if (!snapshot) return
  broadcastCall(snapshot, { reason })
  if (usesSfu(snapshot)) closeRoom(snapshot.id)
}

function broadcastCall(snapshot, extra = {}) {
  if (!snapshot) return
  for (const p of snapshot.participants) {
    sendToUser(p.userId, 'call.state', { call: snapshot, mediaPlan: mediaPlanFor(snapshot, p.userId), ...extra })
  }
}

// Camada de midia atras de uma interface. Ligacao individual e grupo pequeno
// ficam em malha: cada participante negocia direto com cada outro. Grupo
// grande vai para o SFU, e so quem ja atendeu recebe o token da sala.
function mediaPlanFor(snapshot, userId) {
  if (usesSfu(snapshot)) {
    const me = snapshot.participants.find((p) => p.userId === userId)
    const plan = { mode: 'sfu', room: snapshot.id, url: config.livekitUrl }
    if (me?.state === 'joined' && snapshot.state !== 'ended') {
      plan.token = livekitJoinToken({ room: snapshot.id, identity: userId, name: me.displayName })
    }
    return plan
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
      from: {
        id: initiator.id,
        displayName: initiator.display_name,
        username: initiator.username,
        avatarVersion: initiator.avatar_version ?? null,
      },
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

// Sala do SFU acompanha o estado da chamada: quem saiu e removido, e a sala
// fecha quando a chamada termina.
function syncRoom(snapshot, userId) {
  if (!usesSfu(snapshot)) return
  if (snapshot.state === 'ended') closeRoom(snapshot.id)
  else removeFromRoom(snapshot.id, userId)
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
    syncRoom(snapshot, ctx.user.id)
  },

  'call.hangup': (ctx, msg) => {
    const before = callSnapshot(msg.callId)
    const snapshot = leaveCall({ callId: msg.callId, userId: ctx.user.id, clientEventId: msg.clientEventId ?? null })
    broadcastCall(snapshot)
    notifyCancelled(before, snapshot)
    syncRoom(snapshot, ctx.user.id)
    if (snapshot?.kind === 'room') notifyGroupsChanged()
  },

  // Mudo e so aviso: o audio ja foi cortado no proprio celular. Aqui a
  // chamada inteira fica sabendo, para mostrar o icone ao lado da pessoa.
  'call.mute': (ctx, msg) => {
    const snapshot = setMuted({ callId: msg.callId, userId: ctx.user.id, muted: Boolean(msg.muted) })
    if (snapshot.state !== 'ended') broadcastCall(snapshot)
  },

  // Entrar na sala de um grupo. Nao toca para ninguem: quem ja esta dentro
  // recebe o call.state novo, e a lista de grupos atualiza para todos.
  'group.join': (ctx, msg) => {
    const snapshot = joinRoom({
      groupId: Number(msg.groupId),
      userId: ctx.user.id,
      clientEventId: msg.clientEventId ?? null,
      password: msg.password ?? null,
    })
    broadcastCall(snapshot)
    notifyGroupsChanged()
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

// Confere as salas abertas contra quem o LiveKit diz que esta conectado.
export async function reconcileRooms(graceSeconds = config.roomPresenceGraceSeconds) {
  let changed = false
  for (const callId of activeRoomCalls()) {
    const present = await roomMembers(callId)
    if (present === null) continue
    const result = dropAbsent(callId, present, graceSeconds)
    if (!result) continue
    changed = true
    broadcastCall(result.snapshot)
    if (result.snapshot.state === 'ended') closeRoom(callId)
    else for (const userId of result.removed) removeFromRoom(callId, userId)
  }
  if (changed) notifyGroupsChanged()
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
      limits: { maxGroupParticipants: groupLimit(), ringTimeoutSeconds: config.ringTimeoutSeconds },
      online: onlineUserIds(),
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
        if (usesSfu(snapshot)) closeRoom(snapshot.id)
        for (const p of snapshot.participants) {
          if (p.state === 'missed') pushCallCancelled(p.userId, { callId: snapshot.id }).catch(() => {})
        }
      }
      // Convite preso tocando numa chamada que os outros ja atenderam.
      for (const { snapshot, missed } of expireRingingParticipants()) {
        broadcastCall(snapshot)
        for (const userId of missed) pushCallCancelled(userId, { callId: snapshot.id }).catch(() => {})
        if (snapshot.state === 'ended' && usesSfu(snapshot)) closeRoom(snapshot.id)
      }
    } catch (err) {
      console.error('[sweeper] falhou:', err.message)
    }
  }, 5_000)

  const presence = setInterval(() => {
    reconcileRooms().catch((err) => console.error('[salas] conferencia falhou:', err.message))
  }, config.roomPresenceIntervalMs)

  wss.on('close', () => {
    clearInterval(heartbeat)
    clearInterval(sweeper)
    clearInterval(presence)
  })

  return wss
}
