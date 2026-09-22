import express from 'express'
import { addContact, listContacts, removeContact } from '../repo.js'
import { requireAuth } from '../middleware.js'
import { callHistory, callEvents, recordStats, statsSummary } from '../calls.js'

export const appRouter = express.Router()

appRouter.use(requireAuth)

appRouter.get('/contacts', (req, res) => {
  res.json({ contacts: listContacts(req.user.id) })
})

appRouter.post('/contacts', (req, res, next) => {
  try {
    const { username, alias } = req.body ?? {}
    const added = addContact(req.user.id, username, alias ?? null)
    res.status(201).json({ contact: added })
  } catch (err) {
    next(err)
  }
})

appRouter.delete('/contacts/:id', (req, res) => {
  removeContact(req.user.id, Number(req.params.id))
  res.json({ ok: true })
})

appRouter.get('/calls', (req, res) => {
  const limit = Math.min(100, Number(req.query.limit) || 50)
  const offset = Number(req.query.offset) || 0
  res.json({ calls: callHistory({ userId: req.user.id, limit, offset }) })
})

appRouter.get('/calls/:id/events', (req, res) => {
  res.json({ events: callEvents(req.params.id), stats: statsSummary(req.params.id) })
})

// Qualidade medida, nao adivinhada: o app manda amostra a cada poucos segundos.
appRouter.post('/calls/:id/stats', (req, res, next) => {
  try {
    recordStats({ callId: req.params.id, userId: req.user.id, ...(req.body ?? {}) })
    res.json({ ok: true })
  } catch (err) {
    next(err)
  }
})
