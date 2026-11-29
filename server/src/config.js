import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'

// .env minimalista, sem dependencia externa.
function loadDotEnv(file) {
  if (!fs.existsSync(file)) return
  for (const raw of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const line = raw.trim()
    if (!line || line.startsWith('#')) continue
    const eq = line.indexOf('=')
    if (eq < 0) continue
    const key = line.slice(0, eq).trim()
    const value = line.slice(eq + 1).trim().replace(/^["']|["']$/g, '')
    if (process.env[key] === undefined) process.env[key] = value
  }
}

loadDotEnv(path.resolve(process.cwd(), '.env'))

function num(key, fallback) {
  const v = process.env[key]
  if (v === undefined || v === '') return fallback
  const n = Number(v)
  return Number.isFinite(n) ? n : fallback
}

function list(key, fallback = []) {
  const v = process.env[key]
  if (!v) return fallback
  return v.split(',').map((s) => s.trim()).filter(Boolean)
}

let jwtSecret = process.env.JWT_SECRET
let ephemeralSecret = false
if (!jwtSecret) {
  jwtSecret = crypto.randomBytes(48).toString('hex')
  ephemeralSecret = true
}

export const config = {
  port: num('PORT', 8080),
  dbPath: process.env.DB_PATH || './data/voz.db',
  jwtSecret,
  ephemeralSecret,
  accessTokenTtlSeconds: num('ACCESS_TOKEN_TTL_DAYS', 30) * 86400,
  maxGroupParticipants: num('MAX_GROUP_PARTICIPANTS', 4),
  // Grupo ate este tamanho fica em malha, direto entre os celulares.
  meshMaxParticipants: num('MESH_MAX_PARTICIPANTS', 4),
  mediaMode: process.env.MEDIA_MODE || 'mesh',
  // LiveKit: URL que o app usa, e a URL interna que o servidor usa para administrar salas.
  livekitUrl: process.env.LIVEKIT_URL || '',
  livekitApiUrl: (process.env.LIVEKIT_API_URL || 'http://127.0.0.1:7880').replace(/\/$/, ''),
  livekitApiKey: process.env.LIVEKIT_API_KEY || '',
  livekitApiSecret: process.env.LIVEKIT_API_SECRET || '',
  livekitTokenTtlSeconds: num('LIVEKIT_TOKEN_TTL_SECONDS', 600),
  // De quanto em quanto tempo as salas de grupo sao conferidas contra o LiveKit,
  // e quanto tempo quem acabou de entrar tem para conectar antes de contar como ausente.
  roomPresenceIntervalMs: num('ROOM_PRESENCE_INTERVAL_SECONDS', 30) * 1000,
  roomPresenceGraceSeconds: num('ROOM_PRESENCE_GRACE_SECONDS', 45),
  // Quanto tempo a pessoa fica "online" depois que o socket cai, esperando reconectar.
  presenceGraceMs: num('PRESENCE_GRACE_SECONDS', 8) * 1000,
  ringTimeoutSeconds: num('RING_TIMEOUT_SECONDS', 45),
  signupRateLimit: num('SIGNUP_RATE_LIMIT', 10),
  loginRateLimit: num('LOGIN_RATE_LIMIT', 20),
  stunUrls: list('STUN_URLS', ['stun:stun.l.google.com:19302']),
  turnUrls: list('TURN_URLS'),
  turnSecret: process.env.TURN_SECRET || '',
  turnTtlSeconds: num('TURN_TTL_SECONDS', 3600),
  fcmServiceAccount: process.env.FCM_SERVICE_ACCOUNT || '',
}

export function configWarnings() {
  const warnings = []
  if (config.ephemeralSecret) {
    warnings.push('JWT_SECRET nao definido. Um segredo temporario foi gerado e todos os tokens caem no proximo restart.')
  }
  if (!config.turnUrls.length) {
    warnings.push('TURN_URLS vazio. Chamadas entre redes moveis diferentes vao falhar em parte dos casos.')
  } else if (!config.turnSecret) {
    warnings.push('TURN_URLS definido sem TURN_SECRET. Sem o segredo nao da para emitir credencial temporaria.')
  }
  if (config.mediaMode === 'sfu' && !(config.livekitUrl && config.livekitApiKey && config.livekitApiSecret)) {
    warnings.push('MEDIA_MODE=sfu sem LIVEKIT_URL, LIVEKIT_API_KEY e LIVEKIT_API_SECRET. Grupo fica em malha.')
  }
  if (!config.fcmServiceAccount) {
    warnings.push('FCM_SERVICE_ACCOUNT vazio. Push desligado, o celular so recebe chamada com o app vivo em memoria.')
  }
  return warnings
}
