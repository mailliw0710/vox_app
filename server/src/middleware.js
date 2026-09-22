import { config } from './config.js'
import { verifyJwt } from './crypto.js'
import { AppError, findUserById } from './repo.js'

export function userFromToken(token) {
  const payload = verifyJwt(token, config.jwtSecret)
  if (!payload) return null
  const user = findUserById(payload.sub)
  if (!user || user.disabled_at) return null
  return user
}

export function requireAuth(req, _res, next) {
  const header = req.get('authorization') || ''
  const token = header.startsWith('Bearer ') ? header.slice(7) : null
  const user = token ? userFromToken(token) : null
  if (!user) return next(new AppError(401, 'unauthorized', 'Sessao invalida ou expirada.'))
  req.user = user
  return next()
}

export function requireAdmin(req, _res, next) {
  if (!req.user || req.user.is_admin !== 1) {
    return next(new AppError(403, 'forbidden', 'Esta area e so da administracao.'))
  }
  return next()
}

export function errorHandler(err, _req, res, _next) {
  if (err instanceof AppError) {
    return res.status(err.status).json({ error: err.code, message: err.message })
  }
  console.error('[http] erro nao tratado:', err)
  return res.status(500).json({ error: 'internal_error', message: 'Erro interno.' })
}

// Limite simples por IP, suficiente para segurar forca bruta em login e convite.
export function rateLimit({ windowMs = 60_000, max = 30 } = {}) {
  const hits = new Map()
  return (req, _res, next) => {
    const key = req.ip || 'unknown'
    const now = Date.now()
    const entry = hits.get(key)
    if (!entry || entry.resetAt < now) {
      hits.set(key, { count: 1, resetAt: now + windowMs })
      return next()
    }
    entry.count += 1
    if (entry.count > max) {
      return next(new AppError(429, 'rate_limited', 'Muitas tentativas. Espere um pouco.'))
    }
    return next()
  }
}
