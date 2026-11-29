import { config } from './config.js'
import { signJwt } from './crypto.js'

// Chamada em grupo grande passa por um SFU (LiveKit): cada celular manda a voz
// uma vez so para o servidor, em vez de uma copia para cada participante. O
// LiveKit roda no mesmo VPS; este modulo so emite as credenciais e, quando a
// chamada muda, tira da sala quem saiu.

export function sfuEnabled() {
  return config.mediaMode === 'sfu' && Boolean(config.livekitUrl && config.livekitApiKey && config.livekitApiSecret)
}

// Ate meshMaxParticipants o grupo continua em malha, que nao passa pelo
// servidor e funciona no app antigo. Acima disso so o SFU aguenta.
export function groupLimit() {
  return sfuEnabled() ? config.maxGroupParticipants : Math.min(config.maxGroupParticipants, config.meshMaxParticipants)
}

// Sala de grupo vai sempre pelo SFU: gente entra e sai o tempo todo, e o
// tamanho nao e conhecido quando a chamada comeca.
export function usesSfu(snapshot) {
  if (!snapshot || !sfuEnabled()) return false
  if (snapshot.kind === 'room') return true
  return snapshot.kind === 'group' && snapshot.participants.length > config.meshMaxParticipants
}

// Token de entrada numa sala so. Serve para conectar; depois disso o proprio
// LiveKit renova a credencial enquanto a pessoa estiver na sala.
export function livekitJoinToken({ room, identity, name }) {
  return signJwt(
    {
      iss: config.livekitApiKey,
      sub: String(identity),
      name,
      nbf: Math.floor(Date.now() / 1000) - 5,
      video: {
        room,
        roomJoin: true,
        canPublish: true,
        canSubscribe: true,
        canPublishData: false,
        canPublishSources: ['microphone'],
      },
    },
    config.livekitApiSecret,
    config.livekitTokenTtlSeconds
  )
}

function adminToken(room) {
  return signJwt(
    { iss: config.livekitApiKey, video: { room, roomAdmin: true, roomCreate: true, roomList: true } },
    config.livekitApiSecret,
    60
  )
}

async function roomService(method, body) {
  const res = await fetch(`${config.livekitApiUrl}/twirp/livekit.RoomService/${method}`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', authorization: `Bearer ${adminToken(body.room)}` },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(5000),
  })
  // Sala ou pessoa que ja saiu sozinha nao e erro.
  if (res.status === 404) return null
  if (!res.ok) throw new Error(`LiveKit ${method} respondeu ${res.status}`)
  return res.json().catch(() => ({}))
}

// Quem esta conectado de verdade na sala. Sala que ainda nao existe no LiveKit
// esta vazia; erro devolve null, para ninguem ser tirado por falha de rede.
export async function roomMembers(room) {
  try {
    const body = await roomService('ListParticipants', { room })
    return (body?.participants ?? []).map((p) => Number(p.identity)).filter(Number.isInteger)
  } catch (err) {
    console.error('[livekit] listar participantes:', err.message)
    return null
  }
}

// Quem desligou nao pode continuar ouvindo com o token que ainda vale.
export function removeFromRoom(room, userId) {
  roomService('RemoveParticipant', { room, identity: String(userId) })
    .catch((err) => console.error('[livekit] remover participante:', err.message))
}

export function closeRoom(room) {
  roomService('DeleteRoom', { room }).catch((err) => console.error('[livekit] fechar sala:', err.message))
}
