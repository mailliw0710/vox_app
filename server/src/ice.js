import crypto from 'node:crypto'
import { config } from './config.js'

// Credencial temporaria de TURN no esquema "static-auth-secret" do coturn:
// usuario e <expiracao>:<id>, senha e o HMAC-SHA1 disso com o segredo do servidor.
// O app nunca recebe o segredo, so um par que morre sozinho depois do TTL.
export function turnCredential(userId, ttlSeconds = config.turnTtlSeconds) {
  const expiry = Math.floor(Date.now() / 1000) + ttlSeconds
  const username = `${expiry}:${userId}`
  const credential = crypto.createHmac('sha1', config.turnSecret).update(username).digest('base64')
  return { username, credential, expiry }
}

export function iceServersFor(userId) {
  const servers = []
  if (config.stunUrls.length) servers.push({ urls: config.stunUrls })
  if (config.turnUrls.length && config.turnSecret) {
    const { username, credential, expiry } = turnCredential(userId)
    servers.push({ urls: config.turnUrls, username, credential, expiresAt: expiry })
  }
  return servers
}
