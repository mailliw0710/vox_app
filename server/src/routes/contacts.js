import express from 'express'
import {
  AppError,
  MAX_AVATAR_BYTES,
  blockUser,
  cancelContactRequest,
  listBlocked,
  unblockUser,
  listContactRequests,
  requestContact,
  respondContactRequest,
  deleteAvatar,
  getAvatar,
  listContacts,
  removeContact,
  setAvatar,
} from '../repo.js'
import { requireAuth } from '../middleware.js'
import { createGroup, deleteGroup, listGroups, setGroupPassword } from '../groups.js'
import { announceCallEnded, notifyContactsChanged, notifyGroupsChanged, onlineUserIds } from '../signaling.js'
import { callHistory, callEvents, recordStats, statsSummary } from '../calls.js'

export const appRouter = express.Router()

appRouter.use(requireAuth)

appRouter.get('/contacts', (req, res) => {
  const online = new Set(onlineUserIds())
  res.json({ contacts: listContacts(req.user.id).map((c) => ({ ...c, online: online.has(c.id) })) })
})

// Adicionar e mandar um pedido. So vira contato quando a outra pessoa aceita,
// ou na hora se ela ja tinha mandado um pedido para mim.
appRouter.post('/contacts', (req, res, next) => {
  try {
    const result = requestContact(req.user.id, req.body?.username)
    notifyContactsChanged([req.user.id, result.user.id])
    res.status(result.status === 'accepted' ? 200 : 201).json(result)
  } catch (err) {
    next(err)
  }
})

appRouter.delete('/contacts/:id', (req, res) => {
  const other = Number(req.params.id)
  removeContact(req.user.id, other)
  notifyContactsChanged([req.user.id, other])
  res.json({ ok: true })
})

// Bloqueio: some da lista dos dois, e a pessoa bloqueada nao consegue mais
// mandar pedido nem ligar (ligacao individual exige contato).
appRouter.get('/contacts/blocked', (req, res) => {
  res.json({ blocked: listBlocked(req.user.id) })
})

appRouter.post('/contacts/:id/block', (req, res, next) => {
  try {
    const other = Number(req.params.id)
    const user = blockUser(req.user.id, other)
    notifyContactsChanged([req.user.id, other])
    res.json({ blocked: user })
  } catch (err) {
    next(err)
  }
})

appRouter.delete('/contacts/:id/block', (req, res) => {
  unblockUser(req.user.id, Number(req.params.id))
  notifyContactsChanged([req.user.id])
  res.json({ ok: true })
})

appRouter.get('/contacts/requests', (req, res) => {
  res.json(listContactRequests(req.user.id))
})

appRouter.post('/contacts/requests/:id/accept', (req, res, next) => {
  try {
    const result = respondContactRequest(Number(req.params.id), req.user.id, true)
    notifyContactsChanged([result.fromId, result.toId])
    res.json({ ok: true })
  } catch (err) {
    next(err)
  }
})

appRouter.post('/contacts/requests/:id/decline', (req, res, next) => {
  try {
    const result = respondContactRequest(Number(req.params.id), req.user.id, false)
    notifyContactsChanged([result.fromId, result.toId])
    res.json({ ok: true })
  } catch (err) {
    next(err)
  }
})

appRouter.delete('/contacts/requests/:id', (req, res, next) => {
  try {
    const result = cancelContactRequest(Number(req.params.id), req.user.id)
    notifyContactsChanged([result.fromId, result.toId])
    res.json({ ok: true })
  } catch (err) {
    next(err)
  }
})

// Foto de perfil. O app manda a imagem ja recortada e pequena, no corpo cru.
appRouter.put(
  '/me/avatar',
  express.raw({ type: () => true, limit: MAX_AVATAR_BYTES }),
  (req, res, next) => {
    try {
      res.json({ user: setAvatar(req.user.id, req.body) })
    } catch (err) {
      next(err)
    }
  }
)

appRouter.delete('/me/avatar', (req, res) => {
  res.json({ user: deleteAvatar(req.user.id) })
})

appRouter.get('/users/:id/avatar', (req, res, next) => {
  const avatar = getAvatar(Number(req.params.id))
  if (!avatar) return next(new AppError(404, 'avatar_not_found', 'Sem foto.'))
  res.set('Content-Type', avatar.mime)
  res.set('Cache-Control', 'private, max-age=86400')
  return res.send(avatar.data)
})

// Grupos: salas de voz abertas. Todo mundo ve e entra; apagar e so de quem
// criou ou da administracao.
appRouter.get('/groups', (req, res) => {
  res.json({ groups: listGroups(req.user) })
})

appRouter.post('/groups', (req, res, next) => {
  try {
    const group = createGroup(req.user.id, req.body?.name)
    notifyGroupsChanged()
    res.status(201).json({ group })
  } catch (err) {
    next(err)
  }
})

// Definir ou tirar a senha da sala. password vazio ou ausente deixa aberta.
appRouter.put('/groups/:id/password', (req, res, next) => {
  try {
    const group = setGroupPassword(Number(req.params.id), req.user, req.body?.password ?? '')
    notifyGroupsChanged()
    res.json({ group })
  } catch (err) {
    next(err)
  }
})

appRouter.delete('/groups/:id', (req, res, next) => {
  try {
    const { deleted, endedCall } = deleteGroup(Number(req.params.id), req.user)
    announceCallEnded(endedCall, 'group_deleted')
    notifyGroupsChanged()
    res.json({ deleted })
  } catch (err) {
    next(err)
  }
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
