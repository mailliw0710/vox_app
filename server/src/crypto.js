import crypto from 'node:crypto'

const SCRYPT = { N: 16384, r: 8, p: 1 }
const KEYLEN = 64

export function hashPassword(password) {
  const salt = crypto.randomBytes(16)
  const hash = crypto.scryptSync(password, salt, KEYLEN, SCRYPT)
  return { hash: hash.toString('hex'), salt: salt.toString('hex') }
}

export function verifyPassword(password, hashHex, saltHex) {
  try {
    const salt = Buffer.from(saltHex, 'hex')
    const expected = Buffer.from(hashHex, 'hex')
    const actual = crypto.scryptSync(password, salt, expected.length, SCRYPT)
    return crypto.timingSafeEqual(expected, actual)
  } catch {
    return false
  }
}

function b64url(input) {
  return Buffer.from(input).toString('base64url')
}

export function signJwt(payload, secret, ttlSeconds) {
  const now = Math.floor(Date.now() / 1000)
  const body = { ...payload, iat: now, exp: now + ttlSeconds }
  const head = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))
  const data = `${head}.${b64url(JSON.stringify(body))}`
  const sig = crypto.createHmac('sha256', secret).update(data).digest('base64url')
  return `${data}.${sig}`
}

export function verifyJwt(token, secret) {
  if (typeof token !== 'string') return null
  const parts = token.split('.')
  if (parts.length !== 3) return null
  const data = `${parts[0]}.${parts[1]}`
  const expected = crypto.createHmac('sha256', secret).update(data).digest('base64url')
  const a = Buffer.from(expected)
  const b = Buffer.from(parts[2])
  if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) return null
  let payload
  try {
    payload = JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'))
  } catch {
    return null
  }
  if (typeof payload.exp !== 'number' || payload.exp < Math.floor(Date.now() / 1000)) return null
  return payload
}

// Alfabeto sem caracteres que a pessoa confunde ao digitar (0/O, 1/I/L).
const CODE_ALPHABET = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ'

export function generateInviteCode() {
  const pick = () => CODE_ALPHABET[crypto.randomInt(CODE_ALPHABET.length)]
  const block = () => Array.from({ length: 4 }, pick).join('')
  return `${block()}-${block()}`
}

// Senha provisoria que a administracao dita para a pessoa. Mesmo alfabeto do
// convite, para ninguem errar ao digitar. A pessoa troca no primeiro acesso.
export function generateTempPassword() {
  return generateInviteCode()
}

export function normalizeInviteCode(code) {
  if (typeof code !== 'string') return ''
  const clean = code.toUpperCase().replace(/[^0-9A-Z]/g, '')
  if (clean.length !== 8) return clean
  return `${clean.slice(0, 4)}-${clean.slice(4)}`
}

export function randomToken(bytes = 32) {
  return crypto.randomBytes(bytes).toString('base64url')
}
