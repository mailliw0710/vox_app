import express from 'express'
import { createInvites, listInvites, listUsers, revokeInvite, setUserDisabled } from '../repo.js'
import { requireAdmin, requireAuth } from '../middleware.js'
import { callHistory, statsSummary } from '../calls.js'
import { config } from '../config.js'
import { pushEnabled } from '../push.js'
import { onlineUserIds } from '../signaling.js'

export const adminRouter = express.Router()

adminRouter.use(requireAuth, requireAdmin)

adminRouter.get('/invites', (_req, res) => {
  res.json({ invites: listInvites() })
})

// Um codigo por pessoa: manda a lista de nomes e sai um convite para cada um.
adminRouter.post('/invites', (req, res, next) => {
  try {
    const { labels, count, note, expiresAt } = req.body ?? {}
    const names = Array.isArray(labels) ? labels.map((l) => String(l).trim()).filter(Boolean) : []
    const total = names.length || Number(count) || 1
    const invites = createInvites({
      count: total,
      labels: names,
      note: note ?? null,
      expiresAt: expiresAt ?? null,
      createdBy: req.user.id,
    })
    res.status(201).json({ invites })
  } catch (err) {
    next(err)
  }
})

adminRouter.post('/invites/:id/revoke', (req, res, next) => {
  try {
    res.json({ invite: revokeInvite(Number(req.params.id)) })
  } catch (err) {
    next(err)
  }
})

adminRouter.get('/users', (_req, res) => {
  const online = new Set(onlineUserIds())
  res.json({ users: listUsers().map((u) => ({ ...u, online: online.has(u.id) })) })
})

adminRouter.post('/users/:id/disable', (req, res, next) => {
  try {
    res.json({ user: setUserDisabled(Number(req.params.id), true) })
  } catch (err) {
    next(err)
  }
})

adminRouter.post('/users/:id/enable', (req, res, next) => {
  try {
    res.json({ user: setUserDisabled(Number(req.params.id), false) })
  } catch (err) {
    next(err)
  }
})

adminRouter.get('/calls', (req, res) => {
  const limit = Math.min(200, Number(req.query.limit) || 50)
  const calls = callHistory({ limit }).map((call) => ({ ...call, stats: statsSummary(call.id) }))
  res.json({ calls })
})

adminRouter.get('/overview', (_req, res) => {
  const users = listUsers()
  const invites = listInvites()
  res.json({
    users: {
      total: users.length,
      active: users.filter((u) => !u.disabled).length,
      online: onlineUserIds().length,
    },
    invites: {
      available: invites.filter((i) => i.status === 'disponivel').length,
      used: invites.filter((i) => i.status === 'usado').length,
    },
    config: {
      maxGroupParticipants: config.maxGroupParticipants,
      mediaMode: config.mediaMode,
      pushEnabled: pushEnabled(),
      turnConfigured: Boolean(config.turnUrls.length && config.turnSecret),
    },
  })
})
