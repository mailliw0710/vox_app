import express from 'express'
import { config } from '../config.js'
import { signJwt } from '../crypto.js'
import { authenticate, redeemInvite, registerDevice, removeDevice, toPublicUser } from '../repo.js'
import { requireAuth, rateLimit } from '../middleware.js'
import { iceServersFor } from '../ice.js'

export const authRouter = express.Router()

function issueToken(user) {
  return signJwt({ sub: user.id, admin: user.is_admin === 1 }, config.jwtSecret, config.accessTokenTtlSeconds)
}

// Cadastro so com convite individual. O codigo e queimado na mesma transacao.
authRouter.post('/signup', rateLimit({ max: 10 }), (req, res, next) => {
  try {
    const { inviteCode, username, displayName, password, device } = req.body ?? {}
    const user = redeemInvite({ code: inviteCode, username, displayName, password })
    if (device?.pushToken) {
      registerDevice({
        userId: user.id,
        pushToken: device.pushToken,
        platform: device.platform,
        model: device.model,
        appVersion: device.appVersion,
      })
    }
    res.status(201).json({ token: issueToken(user), user: toPublicUser(user) })
  } catch (err) {
    next(err)
  }
})

authRouter.post('/login', rateLimit({ max: 20 }), (req, res, next) => {
  try {
    const { username, password, device } = req.body ?? {}
    const user = authenticate(username, password)
    if (device?.pushToken) {
      registerDevice({
        userId: user.id,
        pushToken: device.pushToken,
        platform: device.platform,
        model: device.model,
        appVersion: device.appVersion,
      })
    }
    res.json({ token: issueToken(user), user: toPublicUser(user) })
  } catch (err) {
    next(err)
  }
})

authRouter.post('/logout', requireAuth, (req, res) => {
  const { pushToken } = req.body ?? {}
  if (pushToken) removeDevice(pushToken)
  res.json({ ok: true })
})

authRouter.get('/me', requireAuth, (req, res) => {
  res.json({ user: toPublicUser(req.user) })
})

// O app pede isso antes de cada chamada, porque a credencial de TURN expira sozinha.
authRouter.get('/ice', requireAuth, (req, res) => {
  res.json({ iceServers: iceServersFor(req.user.id) })
})

authRouter.post('/device', requireAuth, (req, res) => {
  const { pushToken, platform, model, appVersion } = req.body ?? {}
  registerDevice({ userId: req.user.id, pushToken, platform, model, appVersion })
  res.json({ ok: true })
})
