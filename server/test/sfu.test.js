import test from 'node:test'
import assert from 'node:assert/strict'
import http from 'node:http'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { WebSocket } from 'ws'

// LiveKit de mentira: registra as chamadas de administracao de sala e responde
// ListParticipants com quem o teste disser que esta conectado.
const roomCalls = []
const livekitMembers = new Map()
const fakeLivekit = http.createServer((req, res) => {
  let body = ''
  req.on('data', (chunk) => (body += chunk))
  req.on('end', () => {
    const call = { method: req.url.split('/').pop(), auth: req.headers.authorization, body: JSON.parse(body || '{}') }
    roomCalls.push(call)
    res.writeHead(200, { 'content-type': 'application/json' })
    if (call.method === 'ListParticipants') {
      const ids = livekitMembers.get(call.body.room) ?? []
      res.end(JSON.stringify({ participants: ids.map((id) => ({ identity: String(id) })) }))
    } else {
      res.end('{}')
    }
  })
})
await new Promise((resolve) => fakeLivekit.listen(0, '127.0.0.1', resolve))

const dbFile = path.join(os.tmpdir(), `voz-sfu-${process.pid}-${Date.now()}.db`)
process.env.DB_PATH = dbFile
process.env.JWT_SECRET = 'segredo-de-teste'
process.env.SIGNUP_RATE_LIMIT = '200'
process.env.LOGIN_RATE_LIMIT = '200'
process.env.MAX_GROUP_PARTICIPANTS = '50'
process.env.MESH_MAX_PARTICIPANTS = '4'
process.env.MEDIA_MODE = 'sfu'
process.env.LIVEKIT_URL = 'wss://sfu.exemplo'
process.env.LIVEKIT_API_URL = `http://127.0.0.1:${fakeLivekit.address().port}`
process.env.LIVEKIT_API_KEY = 'chave-lk'
process.env.LIVEKIT_API_SECRET = 'segredo-lk'

const { createApp } = await import('../src/app.js')
const { initSignaling, reconcileRooms } = await import('../src/signaling.js')
const { createAdmin } = await import('../src/repo.js')
const { verifyJwt } = await import('../src/crypto.js')

const server = http.createServer(createApp())
const wss = initSignaling(server)
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
const base = `http://127.0.0.1:${server.address().port}`
const wsBase = `ws://127.0.0.1:${server.address().port}/ws`

createAdmin({ username: 'dona', password: 'senha-forte', displayName: 'Administracao' })
let adminToken

test.after(async () => {
  for (const client of wss.clients) client.terminate()
  await new Promise((resolve) => wss.close(resolve))
  server.closeAllConnections?.()
  await new Promise((resolve) => server.close(resolve))
  await new Promise((resolve) => fakeLivekit.close(resolve))
  for (const suffix of ['', '-wal', '-shm']) {
    try {
      fs.unlinkSync(dbFile + suffix)
    } catch {
      // arquivo pode nao existir
    }
  }
})

async function api(method, route, { body, token } = {}) {
  const res = await fetch(base + route, {
    method,
    headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  })
  return { status: res.status, body: await res.json().catch(() => ({})) }
}

class Client {
  constructor(token) {
    this.token = token
    this.queue = []
    this.waiters = []
  }

  async connect() {
    this.ws = new WebSocket(`${wsBase}?token=${encodeURIComponent(this.token)}`)
    this.ws.on('message', (raw) => {
      const msg = JSON.parse(raw.toString())
      const i = this.waiters.findIndex((w) => w.type === msg.type && w.match(msg))
      if (i >= 0) {
        const [waiter] = this.waiters.splice(i, 1)
        clearTimeout(waiter.timer)
        waiter.resolve(msg)
      } else {
        this.queue.push(msg)
      }
    })
    await new Promise((resolve, reject) => {
      this.ws.once('open', resolve)
      this.ws.once('error', reject)
    })
    return this.waitFor('hello')
  }

  waitFor(type, { match = () => true, timeoutMs = 4000 } = {}) {
    const index = this.queue.findIndex((m) => m.type === type && match(m))
    if (index >= 0) return Promise.resolve(this.queue.splice(index, 1)[0])
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`timeout esperando "${type}"`)), timeoutMs)
      this.waiters.push({ type, match, resolve, timer })
    })
  }

  send(type, payload = {}) {
    this.ws.send(JSON.stringify({ type, ...payload }))
  }
}

const people = []
let host

test('prepara um grupo de seis pessoas', async () => {
  const admin = await api('POST', '/api/auth/login', { body: { username: 'dona', password: 'senha-forte' } })
  adminToken = admin.body.token
  const names = ['anfitriao', 'pessoa1', 'pessoa2', 'pessoa3', 'pessoa4', 'pessoa5']
  const inv = await api('POST', '/api/admin/invites', { token: admin.body.token, body: { labels: names } })
  for (const [i, name] of names.entries()) {
    const res = await api('POST', '/api/auth/signup', {
      body: { inviteCode: inv.body.invites[i].code, username: name, displayName: name.toUpperCase(), password: 'senha123' },
    })
    const person = { id: res.body.user.id, token: res.body.token, name }
    person.client = new Client(person.token)
    person.hello = await person.client.connect()
    people.push(person)
  }
  host = people[0]
  for (const p of people.slice(1)) {
    await api('POST', '/api/contacts', { token: host.token, body: { username: p.name } })
    await api('POST', '/api/contacts', { token: p.token, body: { username: host.name } })
  }
  assert.equal(host.hello.limits.maxGroupParticipants, 50)
})

test('grupo grande vai para o SFU, e so quem entrou recebe token', async () => {
  host.client.send('call.start', { targets: people.slice(1).map((p) => p.id), kind: 'group' })
  const started = await host.client.waitFor('call.state', { match: (m) => m.call.kind === 'group' })
  const callId = started.call.id
  assert.equal(started.mediaPlan.mode, 'sfu')
  assert.equal(started.mediaPlan.url, 'wss://sfu.exemplo')

  const claims = verifyJwt(started.mediaPlan.token, 'segredo-lk')
  assert.equal(claims.iss, 'chave-lk')
  assert.equal(claims.sub, String(host.id))
  assert.equal(claims.video.room, callId)
  assert.equal(claims.video.roomJoin, true)
  assert.deepEqual(claims.video.canPublishSources, ['microphone'])

  // tocando ainda nao entra na sala
  const incoming = await people[1].client.waitFor('call.incoming', { match: (m) => m.call.id === callId })
  assert.equal(incoming.mediaPlan.mode, 'sfu')
  assert.equal(incoming.mediaPlan.token, undefined)

  people[1].client.send('call.answer', { callId })
  const answered = await people[1].client.waitFor('call.state', {
    match: (m) => m.call.id === callId && m.mediaPlan.token,
  })
  assert.equal(verifyJwt(answered.mediaPlan.token, 'segredo-lk').sub, String(people[1].id))

  people[2].client.send('call.answer', { callId })
  await people[2].client.waitFor('call.state', { match: (m) => m.call.id === callId && m.mediaPlan.token })

  // quem desliga sai da sala na hora; a chamada continua com os outros dois
  people[1].client.send('call.hangup', { callId })
  await host.client.waitFor('call.state', {
    match: (m) => m.call.id === callId && m.call.participants.find((p) => p.userId === people[1].id).state === 'left',
  })
  await waitUntil(() => roomCalls.some((c) => c.method === 'RemoveParticipant'))
  const removed = roomCalls.find((c) => c.method === 'RemoveParticipant')
  assert.deepEqual(removed.body, { room: callId, identity: String(people[1].id) })
  assert.equal(verifyJwt(removed.auth.slice(7), 'segredo-lk').video.roomAdmin, true)

  // sobrou uma pessoa so: a chamada acaba e a sala fecha
  people[2].client.send('call.hangup', { callId })
  await host.client.waitFor('call.state', { match: (m) => m.call.id === callId && m.call.state === 'ended' })
  await waitUntil(() => roomCalls.some((c) => c.method === 'DeleteRoom' && c.body.room === callId))
})

test('grupo pequeno e ligacao individual continuam em malha', async () => {
  host.client.send('call.start', { targets: people.slice(1, 4).map((p) => p.id), kind: 'group' })
  const small = await host.client.waitFor('call.state', { match: (m) => m.call.state === 'ringing' })
  assert.equal(small.mediaPlan.mode, 'mesh')
  host.client.send('call.hangup', { callId: small.call.id })
  await host.client.waitFor('call.state', { match: (m) => m.call.id === small.call.id && m.call.state === 'ended' })

  host.client.send('call.start', { targets: [people[1].id], kind: 'direct' })
  const direct = await host.client.waitFor('call.state', { match: (m) => m.call.kind === 'direct' })
  assert.equal(direct.mediaPlan.mode, 'mesh')
  host.client.send('call.hangup', { callId: direct.call.id })
})

async function waitUntil(check, timeoutMs = 2000) {
  const end = Date.now() + timeoutMs
  while (!check()) {
    if (Date.now() > end) throw new Error('condicao nao aconteceu a tempo')
    await new Promise((resolve) => setTimeout(resolve, 20))
  }
}

// ------------------------------------------------------------------ grupos

let sala

test('qualquer pessoa cria grupo e todo mundo ve', async () => {
  const created = await api('POST', '/api/groups', { token: people[1].token, body: { name: '  Familia   Silva ' } })
  assert.equal(created.status, 201)
  assert.equal(created.body.group.name, 'Familia Silva')
  assert.equal(created.body.group.canDelete, true)
  sala = created.body.group

  // quem esta online fica sabendo na hora
  await people[3].client.waitFor('groups.changed')

  const seen = await api('GET', '/api/groups', { token: people[4].token })
  const listed = seen.body.groups.find((g) => g.id === sala.id)
  assert.equal(listed.createdBy.id, people[1].id)
  assert.equal(listed.canDelete, false)
  assert.equal(listed.live, null)

  const dup = await api('POST', '/api/groups', { token: people[2].token, body: { name: 'familia silva' } })
  assert.equal(dup.status, 409)
  const empty = await api('POST', '/api/groups', { token: people[2].token, body: { name: '   ' } })
  assert.equal(empty.status, 400)
})

test('entrar no grupo abre a sala sem tocar, e quem chega depois entra na mesma', async () => {
  const [a, b] = [people[4], people[5]]
  a.client.send('group.join', { groupId: sala.id, clientEventId: 'join-a' })
  const first = await a.client.waitFor('call.state', { match: (m) => m.call.kind === 'room' })
  assert.equal(first.call.state, 'answered')
  assert.equal(first.call.groupId, sala.id)
  assert.equal(first.call.topic, 'Familia Silva')
  assert.equal(first.mediaPlan.mode, 'sfu')
  assert.equal(verifyJwt(first.mediaPlan.token, 'segredo-lk').video.room, first.call.id)

  // reenvio do mesmo pedido nao duplica nada
  a.client.send('group.join', { groupId: sala.id, clientEventId: 'join-a' })

  b.client.send('group.join', { groupId: sala.id })
  const second = await b.client.waitFor('call.state', { match: (m) => m.call.kind === 'room' })
  assert.equal(second.call.id, first.call.id)
  // quem ja estava ve a pessoa nova chegar
  await a.client.waitFor('call.state', {
    match: (m) => m.call.id === first.call.id && m.call.participants.some((p) => p.userId === b.id && p.state === 'joined'),
  })

  const seen = await api('GET', '/api/groups', { token: people[1].token })
  const live = seen.body.groups.find((g) => g.id === sala.id).live
  assert.equal(live.count, 2)
  assert.deepEqual(live.participants.map((p) => p.userId).sort(), [a.id, b.id].sort())
  sala.callId = first.call.id
})

test('sair da sala nao derruba quem ficou; a ultima pessoa fecha', async () => {
  const [a, b] = [people[4], people[5]]
  b.client.send('call.hangup', { callId: sala.callId })
  const after = await a.client.waitFor('call.state', {
    match: (m) => m.call.id === sala.callId && m.call.participants.find((p) => p.userId === b.id)?.state === 'left',
  })
  assert.equal(after.call.state, 'answered')

  // voltar para a mesma sala funciona
  b.client.send('group.join', { groupId: sala.id })
  const back = await b.client.waitFor('call.state', {
    match: (m) => m.call.id === sala.callId && m.call.participants.find((p) => p.userId === b.id)?.state === 'joined',
  })
  assert.ok(back.mediaPlan.token)

  // mudo aparece para os outros, e voltar para a sala zera
  b.client.send('call.mute', { callId: sala.callId, muted: true })
  await a.client.waitFor('call.state', {
    match: (m) => m.call.id === sala.callId && m.call.participants.find((p) => p.userId === b.id)?.muted === true,
  })

  b.client.send('call.hangup', { callId: sala.callId })
  a.client.send('call.hangup', { callId: sala.callId })
  await a.client.waitFor('call.state', { match: (m) => m.call.id === sala.callId && m.call.state === 'ended' })
  await waitUntil(() => roomCalls.some((c) => c.method === 'DeleteRoom' && c.body.room === sala.callId))

  const seen = await api('GET', '/api/groups', { token: people[1].token })
  assert.equal(seen.body.groups.find((g) => g.id === sala.id).live, null)
})

test('celular que caiu sem avisar sai da sala na conferencia com o LiveKit', async () => {
  const [a, b] = [people[4], people[5]]
  a.client.send('group.join', { groupId: sala.id })
  const opened = await a.client.waitFor('call.state', {
    match: (m) => m.call.kind === 'room' && m.call.state === 'answered' && m.call.id !== sala.callId,
  })
  b.client.send('group.join', { groupId: sala.id })
  await b.client.waitFor('call.state', { match: (m) => m.call.id === opened.call.id })

  // so "a" esta conectado de verdade; "b" sumiu
  livekitMembers.set(opened.call.id, [a.id])
  await reconcileRooms(0)
  const pruned = await a.client.waitFor('call.state', {
    match: (m) => m.call.id === opened.call.id && m.call.participants.find((p) => p.userId === b.id)?.state === 'left',
  })
  assert.equal(pruned.call.state, 'answered')

  // sem ninguem conectado, a sala fecha
  livekitMembers.set(opened.call.id, [])
  await reconcileRooms(0)
  await a.client.waitFor('call.state', { match: (m) => m.call.id === opened.call.id && m.call.state === 'ended' })
})

test('so quem criou ou a administracao apaga o grupo', async () => {
  const other = await api('DELETE', `/api/groups/${sala.id}`, { token: people[2].token })
  assert.equal(other.status, 403)

  // apagar com gente dentro encerra a chamada para quem estava
  const inside = people[4]
  inside.client.queue.length = 0 // descarta estados das salas dos testes anteriores
  inside.client.send('group.join', { groupId: sala.id })
  const live = await inside.client.waitFor('call.state', {
    match: (m) => m.call.kind === 'room' && m.call.state === 'answered',
  })

  const own = await api('DELETE', `/api/groups/${sala.id}`, { token: people[1].token })
  assert.equal(own.status, 200)
  const ended = await inside.client.waitFor('call.state', {
    match: (m) => m.call.id === live.call.id && m.call.state === 'ended',
  })
  assert.equal(ended.call.endReason, 'group_deleted')

  const gone = await api('GET', '/api/groups', { token: people[1].token })
  assert.equal(gone.body.groups.some((g) => g.id === sala.id), false)

  inside.client.send('group.join', { groupId: sala.id })
  await inside.client.waitFor('error', { match: (m) => m.error === 'group_not_found' })

  const outro = await api('POST', '/api/groups', { token: people[2].token, body: { name: 'Trabalho' } })
  const byAdmin = await api('DELETE', `/api/groups/${outro.body.group.id}`, { token: adminToken })
  assert.equal(byAdmin.status, 200)
})

test('sala com senha: so o dono ou a administracao define, e quem entra precisa acertar', async () => {
  const creator = people[1]
  const outsider = people[2]
  const created = await api('POST', '/api/groups', { token: creator.token, body: { name: 'Reuniao' } })
  assert.equal(created.status, 201)
  const groupId = created.body.group.id
  assert.equal(created.body.group.hasPassword, false)
  assert.equal(created.body.group.canSetPassword, true)

  // quem nao criou e nao e admin nao mexe na senha
  const refused = await api('PUT', `/api/groups/${groupId}/password`, { token: outsider.token, body: { password: 'abcd' } })
  assert.equal(refused.status, 403)
  assert.equal(refused.body.error, 'group_not_owner')

  // senha curta demais e recusada
  const weak = await api('PUT', `/api/groups/${groupId}/password`, { token: creator.token, body: { password: 'ab' } })
  assert.equal(weak.status, 400)

  // o dono poe a senha
  const set = await api('PUT', `/api/groups/${groupId}/password`, { token: creator.token, body: { password: 'abcd' } })
  assert.equal(set.status, 200)
  assert.equal(set.body.group.hasPassword, true)

  // a lista diz que tem senha, mas nunca devolve a senha em si
  const listed = (await api('GET', '/api/groups', { token: outsider.token })).body.groups.find((g) => g.id === groupId)
  assert.equal(listed.hasPassword, true)
  assert.equal(listed.canSetPassword, false)
  assert.ok(!('password' in listed) && !('passwordHash' in listed) && !('password_hash' in listed))

  // senha ausente ou errada nao entra, e a sala nem chega a nascer
  outsider.client.queue.length = 0
  outsider.client.send('group.join', { groupId })
  await outsider.client.waitFor('error', { match: (m) => m.error === 'room_password' })
  outsider.client.send('group.join', { groupId, password: 'xxxx' })
  await outsider.client.waitFor('error', { match: (m) => m.error === 'room_password' })

  // senha certa entra
  outsider.client.send('group.join', { groupId, password: 'abcd' })
  const inRoom = await outsider.client.waitFor('call.state', {
    match: (m) =>
      m.call.kind === 'room' &&
      m.call.state === 'answered' &&
      m.call.participants.some((p) => p.userId === outsider.id && p.state === 'joined'),
  })
  const callId = inRoom.call.id

  // o dono entra sem precisar da senha
  creator.client.queue.length = 0
  creator.client.send('group.join', { groupId })
  await creator.client.waitFor('call.state', {
    match: (m) => m.call.id === callId && m.call.participants.some((p) => p.userId === creator.id && p.state === 'joined'),
  })

  // a administracao tira a senha de um grupo que nao e dela
  const cleared = await api('PUT', `/api/groups/${groupId}/password`, { token: adminToken, body: { password: '' } })
  assert.equal(cleared.status, 200)
  assert.equal(cleared.body.group.hasPassword, false)

  // sem senha, qualquer um entra de novo
  const other = people[3]
  other.client.queue.length = 0
  other.client.send('group.join', { groupId })
  await other.client.waitFor('call.state', {
    match: (m) => m.call.id === callId && m.call.participants.some((p) => p.userId === other.id && p.state === 'joined'),
  })

  // encerra a sala para nao deixar chamada viva para os proximos testes
  for (const p of [outsider, creator, other]) p.client.send('call.hangup', { callId })
  await creator.client.waitFor('call.state', { match: (m) => m.call.id === callId && m.call.state === 'ended' })
})
