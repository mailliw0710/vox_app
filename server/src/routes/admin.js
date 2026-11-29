import express from 'express'
import {
  AppError,
  createInvites,
  deleteInvite,
  deleteUser,
  listInvites,
  listUsers,
  pendingResetCount,
  resetPassword,
  revokeInvite,
  setUserDisabled,
} from '../repo.js'
import { requireAdmin, requireAuth } from '../middleware.js'
import { callHistory, clearCallHistory, deleteCall, statsSummary } from '../calls.js'
import { config } from '../config.js'
import { pushEnabled } from '../push.js'
import { evictUser, onlineUserIds } from '../signaling.js'
import { groupLimit, sfuEnabled } from '../livekit.js'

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

// Remove da lista convite usado, cancelado ou expirado. Disponivel nao sai.
adminRouter.delete('/invites/:id', (req, res, next) => {
  try {
    res.json({ deleted: deleteInvite(Number(req.params.id)) })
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
    const user = setUserDisabled(Number(req.params.id), true)
    // Desativar derruba na hora: sai das chamadas e o app volta para a entrada.
    evictUser(user.id)
    res.json({ user })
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

// Gera uma senha provisoria. Ela aparece uma vez so, aqui na resposta, para a
// administracao passar a pessoa. No primeiro acesso o app pede uma senha nova.
adminRouter.post('/users/:id/reset-password', (req, res, next) => {
  try {
    res.json(resetPassword(Number(req.params.id), { actorId: req.user.id }))
  } catch (err) {
    next(err)
  }
})

// Excluir de vez, com ou sem historico. As chamadas que a pessoa comecou saem
// junto; a pessoa e tirada das chamadas ao vivo antes.
adminRouter.delete('/users/:id', (req, res, next) => {
  try {
    const id = Number(req.params.id)
    if (id === req.user.id) {
      return next(new AppError(409, 'nao_pode_excluir_a_si', 'Nao da para excluir a propria conta.'))
    }
    evictUser(id)
    res.json({ deleted: deleteUser(id, { actorId: req.user.id }) })
  } catch (err) {
    next(err)
  }
})

adminRouter.get('/calls', (req, res) => {
  const limit = Math.min(200, Number(req.query.limit) || 50)
  const calls = callHistory({ limit }).map((call) => ({ ...call, stats: statsSummary(call.id) }))
  res.json({ calls })
})

// Limpar historico de chamadas: todas as encerradas de uma vez, ou uma so.
// Chamada em andamento nao sai.
adminRouter.delete('/calls', (_req, res) => {
  res.json({ removed: clearCallHistory() })
})

adminRouter.delete('/calls/:id', (req, res, next) => {
  try {
    res.json({ deleted: deleteCall(req.params.id) })
  } catch (err) {
    next(err)
  }
})

adminRouter.get('/overview', (_req, res) => {
  const users = listUsers()
  const invites = listInvites()
  res.json({
    users: {
      total: users.length,
      active: users.filter((u) => !u.disabled).length,
      online: onlineUserIds().length,
      passwordResets: pendingResetCount(),
    },
    invites: {
      available: invites.filter((i) => i.status === 'disponivel').length,
      used: invites.filter((i) => i.status === 'usado').length,
    },
    config: {
      maxGroupParticipants: groupLimit(),
      mediaMode: config.mediaMode,
      sfuEnabled: sfuEnabled(),
      pushEnabled: pushEnabled(),
      turnConfigured: Boolean(config.turnUrls.length && config.turnSecret),
    },
  })
})
