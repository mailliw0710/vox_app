import test from 'node:test'
import assert from 'node:assert/strict'
import http from 'node:http'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { WebSocket } from 'ws'

const dbFile = path.join(os.tmpdir(), `voz-test-${process.pid}-${Date.now()}.db`)
process.env.DB_PATH = dbFile
process.env.JWT_SECRET = 'segredo-de-teste'
process.env.RING_TIMEOUT_SECONDS = '2'
process.env.MAX_GROUP_PARTICIPANTS = '4'

const { createApp } = await import('../src/app.js')
const { initSignaling } = await import('../src/signaling.js')
const { createAdmin } = await import('../src/repo.js')

const server = http.createServer(createApp())
const wss = initSignaling(server)
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
const base = `http://127.0.0.1:${server.address().port}`
const wsBase = `ws://127.0.0.1:${server.address().port}/ws`

const admin = createAdmin({ username: 'dona', password: 'senha-forte', displayName: 'Administracao' })

test.after(async () => {
  for (const client of wss.clients) client.terminate()
  await new Promise((resolve) => wss.close(resolve))
  server.closeAllConnections?.()
  await new Promise((resolve) => server.close(resolve))
  for (const suffix of ['', '-wal', '-shm']) {
    try {
      fs.unlinkSync(dbFile + suffix)
    } catch {
      // arquivo pode nao existir, tudo bem
    }
  }
})

async function api(method, route, { body, token } = {}) {
  const res = await fetch(base + route, {
    method,
    headers: {
      'content-type': 'application/json',
      ...(token ? { authorization: `Bearer ${token}` } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  })
  const json = await res.json().catch(() => ({}))
  return { status: res.status, body: json }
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
      const waiterIndex = this.waiters.findIndex((w) => w.type === msg.type && w.match(msg))
      if (waiterIndex >= 0) {
        const [waiter] = this.waiters.splice(waiterIndex, 1)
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

  // O servidor manda um call.state por transicao, entao a fila acumula.
  // Esperar por um estado especifico e o unico jeito honesto de assertar.
  waitFor(type, { match = () => true, timeoutMs = 4000 } = {}) {
    const index = this.queue.findIndex((m) => m.type === type && match(m))
    if (index >= 0) return Promise.resolve(this.queue.splice(index, 1)[0])
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const i = this.waiters.findIndex((w) => w.timer === timer)
        if (i >= 0) this.waiters.splice(i, 1)
        reject(new Error(`timeout esperando "${type}". Fila: ${this.queue.map((m) => m.type).join(', ')}`))
      }, timeoutMs)
      this.waiters.push({ type, match, resolve, timer })
    })
  }

  waitForCallState(callId, state, timeoutMs = 4000) {
    return this.waitFor('call.state', {
      timeoutMs,
      match: (m) => m.call?.id === callId && m.call?.state === state,
    })
  }

  send(type, payload = {}) {
    this.ws.send(JSON.stringify({ type, ...payload }))
  }

  close() {
    this.ws?.close()
  }
}

let adminToken
let maria
let joao

test('administracao entra e o painel responde', async () => {
  const login = await api('POST', '/api/auth/login', { body: { username: 'dona', password: 'senha-forte' } })
  assert.equal(login.status, 200)
  assert.equal(login.body.user.isAdmin, true)
  adminToken = login.body.token

  const overview = await api('GET', '/api/admin/overview', { token: adminToken })
  assert.equal(overview.status, 200)
  assert.equal(overview.body.users.total, 1)
})

test('senha errada nao entra', async () => {
  const res = await api('POST', '/api/auth/login', { body: { username: 'dona', password: 'errada' } })
  assert.equal(res.status, 401)
  assert.equal(res.body.error, 'invalid_credentials')
})

test('gera um convite por pessoa', async () => {
  const res = await api('POST', '/api/admin/invites', {
    token: adminToken,
    body: { labels: ['Maria', 'Joao'] },
  })
  assert.equal(res.status, 201)
  assert.equal(res.body.invites.length, 2)
  assert.notEqual(res.body.invites[0].code, res.body.invites[1].code)
  assert.match(res.body.invites[0].code, /^[2-9A-Z]{4}-[2-9A-Z]{4}$/)
  maria = { invite: res.body.invites[0] }
  joao = { invite: res.body.invites[1] }
})

test('convite individual serve uma vez so', async () => {
  const first = await api('POST', '/api/auth/signup', {
    body: { inviteCode: maria.invite.code, username: 'maria', displayName: 'Maria', password: 'maria123' },
  })
  assert.equal(first.status, 201)
  maria.token = first.body.token
  maria.id = first.body.user.id

  // segunda pessoa tentando o mesmo codigo
  const second = await api('POST', '/api/auth/signup', {
    body: { inviteCode: maria.invite.code, username: 'penetra', password: 'penetra123' },
  })
  assert.equal(second.status, 409)
  assert.equal(second.body.error, 'invite_already_used')
})

test('codigo digitado sem hifen e minusculo ainda funciona', async () => {
  const sloppy = joao.invite.code.toLowerCase().replace('-', ' ')
  const res = await api('POST', '/api/auth/signup', {
    body: { inviteCode: sloppy, username: 'joao', displayName: 'Joao', password: 'joao1234' },
  })
  assert.equal(res.status, 201)
  joao.token = res.body.token
  joao.id = res.body.user.id
})

test('codigo inventado e recusado', async () => {
  const res = await api('POST', '/api/auth/signup', {
    body: { inviteCode: 'ZZZZ-ZZZZ', username: 'ninguem', password: 'senha123' },
  })
  assert.equal(res.status, 404)
})

test('convite cancelado antes do uso nao cadastra', async () => {
  const created = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Teste'] } })
  const invite = created.body.invites[0]
  const revoked = await api('POST', `/api/admin/invites/${invite.id}/revoke`, { token: adminToken })
  assert.equal(revoked.status, 200)
  assert.equal(revoked.body.invite.status, 'revogado')

  const res = await api('POST', '/api/auth/signup', {
    body: { inviteCode: invite.code, username: 'barrado', password: 'senha123' },
  })
  assert.equal(res.status, 403)
  assert.equal(res.body.error, 'invite_revoked')
})

test('so liga para quem esta na lista', async () => {
  const client = new Client(maria.token)
  await client.connect()
  client.send('call.start', { targets: [joao.id], kind: 'direct' })
  const err = await client.waitFor('error')
  assert.equal(err.error, 'not_a_contact')
  client.close()
})

test('ligacao individual: toca, atende, desliga', async () => {
  await api('POST', '/api/contacts', { token: maria.token, body: { username: 'joao' } })
  await api('POST', '/api/contacts', { token: joao.token, body: { username: 'maria' } })

  const a = new Client(maria.token)
  const b = new Client(joao.token)
  await a.connect()
  await b.connect()

  a.send('call.start', { targets: [joao.id], kind: 'direct', clientEventId: 'evt-1' })

  const incoming = await b.waitFor('call.incoming')
  assert.equal(incoming.call.state, 'ringing')
  assert.equal(incoming.from.displayName, 'Maria')
  assert.equal(incoming.mediaPlan.mode, 'mesh')
  assert.equal(incoming.mediaPlan.peers.length, 1)

  const callId = incoming.call.id
  const started = await a.waitForCallState(callId, 'ringing')
  assert.ok(Array.isArray(started.iceServers))

  // repasse de SDP entre os dois
  a.send('signal', { callId, to: joao.id, signal: { kind: 'offer', sdp: 'v=0 fake' } })
  const relayed = await b.waitFor('signal')
  assert.equal(relayed.from, maria.id)
  assert.equal(relayed.signal.sdp, 'v=0 fake')

  b.send('call.answer', { callId, clientEventId: 'evt-2' })
  const answeredForA = await a.waitForCallState(callId, 'answered')
  assert.equal(answeredForA.call.participants.find((p) => p.userId === joao.id).state, 'joined')

  // reenvio do mesmo evento nao pode quebrar nem duplicar
  b.send('call.answer', { callId, clientEventId: 'evt-2' })
  const repeat = await b.waitForCallState(callId, 'answered')
  assert.equal(repeat.call.answeredAt, answeredForA.call.answeredAt)

  a.send('call.hangup', { callId, clientEventId: 'evt-3' })
  const endedForB = await b.waitForCallState(callId, 'ended')
  assert.equal(endedForB.call.endReason, 'hangup')

  const history = await api('GET', `/api/calls/${callId}/events`, { token: maria.token })
  const types = history.body.events.map((e) => e.type)
  assert.deepEqual(types, ['call.started', 'call.answered', 'call.left'])

  a.close()
  b.close()
})

test('repasse para quem nao esta na chamada e recusado', async () => {
  const outsider = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Ana'] } })
  const signup = await api('POST', '/api/auth/signup', {
    body: { inviteCode: outsider.body.invites[0].code, username: 'ana', displayName: 'Ana', password: 'ana12345' },
  })
  const ana = { token: signup.body.token, id: signup.body.user.id }

  const a = new Client(maria.token)
  const b = new Client(joao.token)
  const c = new Client(ana.token)
  await a.connect()
  await b.connect()
  await c.connect()

  a.send('call.start', { targets: [joao.id], kind: 'direct' })
  const incoming = await b.waitFor('call.incoming')

  c.send('signal', { callId: incoming.call.id, to: joao.id, signal: { kind: 'offer' } })
  const err = await c.waitFor('error')
  assert.equal(err.error, 'not_in_call')

  a.send('call.hangup', { callId: incoming.call.id })
  a.close(); b.close(); c.close()
})

test('chamada nao atendida vira perdida sozinha', async () => {
  const a = new Client(maria.token)
  const b = new Client(joao.token)
  await a.connect()
  await b.connect()

  a.send('call.start', { targets: [joao.id], kind: 'direct' })
  const incoming = await b.waitFor('call.incoming')
  await a.waitForCallState(incoming.call.id, 'ringing')

  const timedOut = await a.waitForCallState(incoming.call.id, 'ended', 12000)
  assert.equal(timedOut.call.endReason, 'timeout')
  assert.equal(timedOut.call.participants.find((p) => p.userId === joao.id).state, 'missed')

  a.close()
  b.close()
})

test('estado da chamada sobrevive a queda de conexao', async () => {
  const a = new Client(maria.token)
  const b = new Client(joao.token)
  await a.connect()
  await b.connect()

  a.send('call.start', { targets: [joao.id], kind: 'direct' })
  const incoming = await b.waitFor('call.incoming')
  b.send('call.answer', { callId: incoming.call.id })
  await a.waitForCallState(incoming.call.id, 'answered')

  // o app de Joao morre e volta
  b.close()
  const b2 = new Client(joao.token)
  const hello = await b2.connect()
  assert.equal(hello.activeCalls.length, 1)
  assert.equal(hello.activeCalls[0].id, incoming.call.id)
  assert.equal(hello.activeCalls[0].state, 'answered')

  b2.send('call.hangup', { callId: incoming.call.id })
  const ended = await a.waitForCallState(incoming.call.id, 'ended')
  assert.equal(ended.call.endReason, 'hangup')

  a.close()
  b2.close()
})

test('grupo respeita o limite configurado', async () => {
  const extras = await api('POST', '/api/admin/invites', {
    token: adminToken,
    body: { labels: ['P1', 'P2', 'P3', 'P4'] },
  })
  const ids = []
  for (const [i, invite] of extras.body.invites.entries()) {
    const res = await api('POST', '/api/auth/signup', {
      body: { inviteCode: invite.code, username: `grupo${i}`, displayName: `Grupo ${i}`, password: 'senha123' },
    })
    ids.push(res.body.user.id)
    await api('POST', '/api/contacts', { token: maria.token, body: { username: `grupo${i}` } })
  }

  const a = new Client(maria.token)
  await a.connect()

  a.send('call.start', { targets: ids, kind: 'group' })
  const err = await a.waitFor('error')
  assert.equal(err.error, 'group_too_large')

  a.send('call.start', { targets: ids.slice(0, 3), kind: 'group' })
  const ok = await a.waitFor('call.state', { match: (m) => m.call.kind === 'group' })
  assert.equal(ok.call.participants.length, 4)
  assert.equal(ok.mediaPlan.peers.length, 3)

  a.send('call.hangup', { callId: ok.call.id })
  a.close()
})

test('acesso desativado nao entra e nao recebe chamada', async () => {
  const disabled = await api('POST', `/api/admin/users/${joao.id}/disable`, { token: adminToken })
  assert.equal(disabled.status, 200)

  const login = await api('POST', '/api/auth/login', { body: { username: 'joao', password: 'joao1234' } })
  assert.equal(login.status, 403)
  assert.equal(login.body.error, 'user_disabled')

  const a = new Client(maria.token)
  await a.connect()
  a.send('call.start', { targets: [joao.id], kind: 'direct' })
  const err = await a.waitFor('error')
  assert.equal(err.error, 'callee_disabled')
  a.close()

  await api('POST', `/api/admin/users/${joao.id}/enable`, { token: adminToken })
})

test('qualidade medida aparece no historico', async () => {
  const a = new Client(maria.token)
  const b = new Client(joao.token)
  await a.connect()
  await b.connect()

  a.send('call.start', { targets: [joao.id], kind: 'direct' })
  const incoming = await b.waitFor('call.incoming')
  b.send('call.answer', { callId: incoming.call.id })
  await a.waitForCallState(incoming.call.id, 'answered')

  a.send('stats', { callId: incoming.call.id, sample: { rttMs: 80, jitterMs: 12, packetLossPct: 1.5, relayed: true } })
  await new Promise((r) => setTimeout(r, 150))

  a.send('call.hangup', { callId: incoming.call.id })
  await b.waitForCallState(incoming.call.id, 'ended')

  const res = await api('GET', `/api/calls/${incoming.call.id}/events`, { token: maria.token })
  assert.equal(res.body.stats.samples, 1)
  assert.equal(res.body.stats.avgJitterMs, 12)
  assert.equal(res.body.stats.usedRelay, true)

  a.close()
  b.close()
})

test('painel lista as chamadas com a qualidade medida', async () => {
  const res = await api('GET', '/api/admin/calls?limit=10', { token: adminToken })
  assert.equal(res.status, 200)
  assert.ok(res.body.calls.length > 0)
  const withStats = res.body.calls.find((c) => c.stats)
  assert.ok(withStats, 'esperava ao menos uma chamada com amostra de qualidade')
  assert.equal(withStats.stats.usedRelay, true)
  assert.ok(res.body.calls.every((c) => Array.isArray(c.participants)))
})

test('usuario comum nao entra na area de administracao', async () => {
  const res = await api('GET', '/api/admin/users', { token: maria.token })
  assert.equal(res.status, 403)
  assert.equal(res.body.error, 'forbidden')
})

test('sem token o WebSocket e fechado', async () => {
  const ws = new WebSocket(`${wsBase}?token=invalido`)
  const code = await new Promise((resolve) => ws.once('close', resolve))
  assert.equal(code, 4001)
})
