import crypto from 'node:crypto'
import fs from 'node:fs'
import { config } from './config.js'
import { devicesForUser, removeDevice } from './repo.js'

// Push e um servico de terceiro: nao controlo latencia, cota nem formato de erro.
// Por isso ele fica atras desta camada, o resto do servidor nunca fala com o Google direto,
// e quando o push falha a chamada nao quebra, so nao acorda o aparelho.

const FCM_SCOPE = 'https://www.googleapis.com/auth/firebase.messaging'
const TOKEN_URL = 'https://oauth2.googleapis.com/token'

let serviceAccount = null
let cachedToken = null

function loadServiceAccount() {
  if (serviceAccount !== null) return serviceAccount
  if (!config.fcmServiceAccount || !fs.existsSync(config.fcmServiceAccount)) {
    serviceAccount = false
    return serviceAccount
  }
  serviceAccount = JSON.parse(fs.readFileSync(config.fcmServiceAccount, 'utf8'))
  return serviceAccount
}

export function pushEnabled() {
  return Boolean(loadServiceAccount())
}

async function accessToken() {
  const account = loadServiceAccount()
  if (!account) return null
  const now = Math.floor(Date.now() / 1000)
  if (cachedToken && cachedToken.expiresAt > now + 60) return cachedToken.value

  const header = Buffer.from(JSON.stringify({ alg: 'RS256', typ: 'JWT' })).toString('base64url')
  const claim = Buffer.from(
    JSON.stringify({
      iss: account.client_email,
      scope: FCM_SCOPE,
      aud: TOKEN_URL,
      iat: now,
      exp: now + 3600,
    })
  ).toString('base64url')
  const signature = crypto
    .createSign('RSA-SHA256')
    .update(`${header}.${claim}`)
    .sign(account.private_key)
    .toString('base64url')

  const res = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
      assertion: `${header}.${claim}.${signature}`,
    }),
  })
  if (!res.ok) throw new Error(`FCM auth falhou: ${res.status} ${await res.text()}`)
  const json = await res.json()
  cachedToken = { value: json.access_token, expiresAt: now + Number(json.expires_in || 3600) }
  return cachedToken.value
}

// Mensagem de dados com prioridade alta e sem notification: quem desenha o
// aviso de chamada e o proprio app, via Telecom, nao a bandeja do sistema.
function buildMessage(pushToken, payload) {
  return {
    message: {
      token: pushToken,
      android: {
        priority: 'HIGH',
        ttl: '45s',
        direct_boot_ok: true,
      },
      data: Object.fromEntries(Object.entries(payload).map(([k, v]) => [k, String(v)])),
    },
  }
}

export async function pushIncomingCall(userId, { callId, kind, fromName, fromId }) {
  const account = loadServiceAccount()
  if (!account) return { sent: 0, skipped: 'push_disabled' }

  const devices = devicesForUser(userId)
  if (!devices.length) return { sent: 0, skipped: 'no_devices' }

  let token
  try {
    token = await accessToken()
  } catch (err) {
    console.error('[push] nao consegui autenticar no FCM:', err.message)
    return { sent: 0, error: 'auth_failed' }
  }

  const url = `https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`
  let sent = 0
  for (const device of devices) {
    try {
      const res = await fetch(url, {
        method: 'POST',
        headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' },
        body: JSON.stringify(buildMessage(device.push_token, { type: 'call.incoming', callId, kind, fromName, fromId })),
      })
      if (res.ok) {
        sent += 1
        continue
      }
      const body = await res.text()
      // token morto: o aparelho desinstalou ou o FCM rodou o token. Limpa e segue.
      if (res.status === 404 || body.includes('UNREGISTERED') || body.includes('INVALID_ARGUMENT')) {
        removeDevice(device.push_token)
      }
      console.error('[push] envio recusado:', res.status, body.slice(0, 200))
    } catch (err) {
      console.error('[push] falha de rede:', err.message)
    }
  }
  return { sent }
}

export async function pushCallCancelled(userId, { callId }) {
  const account = loadServiceAccount()
  if (!account) return { sent: 0, skipped: 'push_disabled' }
  const devices = devicesForUser(userId)
  if (!devices.length) return { sent: 0 }
  let token
  try {
    token = await accessToken()
  } catch {
    return { sent: 0, error: 'auth_failed' }
  }
  const url = `https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`
  let sent = 0
  for (const device of devices) {
    try {
      const res = await fetch(url, {
        method: 'POST',
        headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' },
        body: JSON.stringify(buildMessage(device.push_token, { type: 'call.cancelled', callId })),
      })
      if (res.ok) sent += 1
    } catch {
      // cancelamento perdido nao e critico: o app derruba a chamada pelo timeout
    }
  }
  return { sent }
}
