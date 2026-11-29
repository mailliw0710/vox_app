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
process.env.SIGNUP_RATE_LIMIT = '200'
process.env.LOGIN_RATE_LIMIT = '200'
process.env.PRESENCE_GRACE_SECONDS = '0.2'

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

test('nome que ja tem convite disponivel nao ganha um segundo', async () => {
  const antes = await api('GET', '/api/admin/invites', { token: adminToken })

  const res = await api('POST', '/api/admin/invites', {
    token: adminToken,
    body: { labels: ['Maria'] },
  })
  assert.equal(res.status, 409)
  assert.equal(res.body.error, 'invite_label_duplicada')

  // recusa a lista inteira sem gravar nada
  const depois = await api('GET', '/api/admin/invites', { token: adminToken })
  assert.equal(depois.body.invites.length, antes.body.invites.length)
})

test('nome repetido na mesma lista vira um convite so', async () => {
  const res = await api('POST', '/api/admin/invites', {
    token: adminToken,
    body: { labels: ['Clara', 'clara', 'CLARA'] },
  })
  assert.equal(res.status, 201)
  assert.equal(res.body.invites.length, 1)
  assert.equal(res.body.invites[0].label, 'Clara')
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

// Chamada de tres: o terceiro atende depois. Enquanto o convite dele toca, a
// cadeira fica 'ringing' no plano de todos (ninguem oferece midia para quem
// ainda nao atendeu), e ao atender ela vira 'joined' para os dois que ja
// estavam na linha. Era aqui que a voz do terceiro nao chegava em um dos lados.
test('terceiro que atende depois entra na malha dos dois', async () => {
  const extras = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['T1', 'T2'] } })
  const people = []
  for (const [i, invite] of extras.body.invites.entries()) {
    const res = await api('POST', '/api/auth/signup', {
      body: { inviteCode: invite.code, username: `tres${i}`, displayName: `Tres ${i}`, password: 'senha123' },
    })
    await api('POST', '/api/contacts', { token: maria.token, body: { username: `tres${i}` } })
    await api('POST', '/api/contacts', { token: res.body.token, body: { username: 'maria' } })
    people.push({ id: res.body.user.id, token: res.body.token })
  }

  const a = new Client(maria.token)
  const b = new Client(people[0].token)
  const c = new Client(people[1].token)
  await a.connect()
  await b.connect()
  await c.connect()

  a.send('call.start', { targets: [people[0].id, people[1].id], kind: 'group' })
  const started = await a.waitFor('call.state', { match: (m) => m.call.kind === 'group' })
  const callId = started.call.id
  await b.waitFor('call.incoming', { match: (m) => m.call.id === callId })
  await c.waitFor('call.incoming', { match: (m) => m.call.id === callId })

  // o primeiro atende: a chamada vira 'answered' para todos
  b.send('call.answer', { callId })
  const afterB = await a.waitForCallState(callId, 'answered')
  assert.equal(afterB.mediaPlan.peers.find((p) => p.userId === people[0].id).state, 'joined')
  assert.equal(afterB.mediaPlan.peers.find((p) => p.userId === people[1].id).state, 'ringing')

  // o terceiro recebe a chamada ja atendida, mas a cadeira dele continua tocando:
  // e o que o app usa para seguir mostrando a tela de atender, em vez de entrar
  // na chamada sem nunca mandar o call.answer.
  const ringingForC = await c.waitForCallState(callId, 'answered')
  assert.equal(ringingForC.call.participants.find((p) => p.userId === people[1].id).state, 'ringing')

  // agora ele atende: os dois que estavam na linha passam a ver 'joined', e cada
  // par tem exatamente um ofertante
  c.send('call.answer', { callId })
  for (const [client, selfId] of [[a, maria.id], [b, people[0].id]]) {
    const plan = await client.waitFor('call.state', {
      match: (m) => m.call.id === callId && m.mediaPlan.peers.find((p) => p.userId === people[1].id)?.state === 'joined',
    })
    const peer = plan.mediaPlan.peers.find((p) => p.userId === people[1].id)
    assert.equal(peer.shouldOffer, selfId < people[1].id)
  }
  const planForC = await c.waitFor('call.state', {
    match: (m) => m.call.id === callId && m.call.participants.every((p) => p.state === 'joined'),
  })
  assert.equal(planForC.mediaPlan.peers.length, 2)
  for (const peer of planForC.mediaPlan.peers) {
    assert.equal(peer.state, 'joined')
    assert.equal(peer.shouldOffer, people[1].id < peer.userId)
  }

  a.send('call.hangup', { callId })
  a.close(); b.close(); c.close()
})

// Convite que ninguem atende numa chamada que ja esta em andamento: a cadeira
// nao pode ficar tocando para sempre, senao ela nunca recebe midia de ninguem
// e some da conversa sem ninguem entender por que.
test('convite esquecido numa chamada em andamento vira perdido', async () => {
  const extras = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['E1'] } })
  const invite = extras.body.invites[0]
  const res = await api('POST', '/api/auth/signup', {
    body: { inviteCode: invite.code, username: 'esquecido', displayName: 'Esquecido', password: 'senha123' },
  })
  await api('POST', '/api/contacts', { token: maria.token, body: { username: 'esquecido' } })
  await api('POST', '/api/contacts', { token: res.body.token, body: { username: 'maria' } })

  const a = new Client(maria.token)
  const b = new Client(joao.token)
  const c = new Client(res.body.token)
  await a.connect()
  await b.connect()
  await c.connect()

  a.send('call.start', { targets: [joao.id, res.body.user.id], kind: 'group' })
  const started = await a.waitFor('call.state', { match: (m) => m.call.kind === 'group' })
  const callId = started.call.id
  await c.waitFor('call.incoming', { match: (m) => m.call.id === callId })

  b.send('call.answer', { callId })
  await a.waitForCallState(callId, 'answered')

  const swept = await a.waitFor('call.state', {
    timeoutMs: 12000,
    match: (m) =>
      m.call.id === callId && m.call.participants.find((p) => p.userId === res.body.user.id)?.state === 'missed',
  })
  // a chamada dos dois que atenderam continua de pe
  assert.equal(swept.call.state, 'answered')
  assert.equal(swept.mediaPlan.peers.length, 1)
  assert.equal(swept.mediaPlan.peers[0].userId, joao.id)

  a.send('call.hangup', { callId })
  a.close(); b.close(); c.close()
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
    await api('POST', '/api/contacts', { token: res.body.token, body: { username: 'maria' } })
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

test('excluir pessoa sem historico tira ela da lista', async () => {
  const conv = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Bruno'] } })
  const signup = await api('POST', '/api/auth/signup', {
    body: { inviteCode: conv.body.invites[0].code, username: 'bruno', displayName: 'Bruno', password: 'bruno123' },
  })
  assert.equal(signup.status, 201)
  const brunoId = signup.body.user.id

  const del = await api('DELETE', `/api/admin/users/${brunoId}`, { token: adminToken })
  assert.equal(del.status, 200)
  assert.equal(del.body.deleted.username, 'bruno')

  const users = await api('GET', '/api/admin/users', { token: adminToken })
  assert.equal(users.body.users.some((u) => u.id === brunoId), false)

  // o convite gasto sai junto, entao o codigo nao fica orfao na lista
  const invites = await api('GET', '/api/admin/invites', { token: adminToken })
  assert.equal(invites.body.invites.some((i) => i.code === conv.body.invites[0].code), false)
})

test('administracao exclui quem tem historico; a pessoa cai na hora', async () => {
  const conv = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Hist A', 'Hist B'] } })
  const mk = async (i, username) => {
    const r = await api('POST', '/api/auth/signup', {
      body: { inviteCode: conv.body.invites[i].code, username, displayName: username, password: 'senha123' },
    })
    return { id: r.body.user.id, token: r.body.token }
  }
  const a = await mk(0, 'hista')
  const b = await mk(1, 'histb')
  await api('POST', '/api/contacts', { token: a.token, body: { username: 'histb' } })
  await api('POST', '/api/contacts', { token: b.token, body: { username: 'hista' } })

  const ca = new Client(a.token)
  await ca.connect()
  const cb = new Client(b.token)
  await cb.connect()

  // uma chamada encerrada no historico e outra ao vivo
  ca.send('call.start', { targets: [b.id], kind: 'direct' })
  const first = await ca.waitFor('call.state', { match: (m) => m.call.state === 'ringing' })
  ca.send('call.hangup', { callId: first.call.id })
  await ca.waitForCallState(first.call.id, 'ended')

  ca.send('call.start', { targets: [b.id], kind: 'direct' })
  const live = await ca.waitFor('call.state', { match: (m) => m.call.id !== first.call.id && m.call.state === 'ringing' })
  cb.send('call.answer', { callId: live.call.id })
  await cb.waitForCallState(live.call.id, 'answered')

  const closed = new Promise((resolve) => ca.ws.once('close', (code) => resolve(code)))
  const res = await api('DELETE', `/api/admin/users/${a.id}`, { token: adminToken })
  assert.equal(res.status, 200)
  assert.equal(res.body.deleted.username, 'hista')

  // quem estava na chamada ve ela acabar; o socket de quem saiu fecha
  await cb.waitForCallState(live.call.id, 'ended')
  assert.equal(await closed, 4001)

  const users = await api('GET', '/api/admin/users', { token: adminToken })
  assert.equal(users.body.users.some((u) => u.id === a.id), false)
  const history = await api('GET', '/api/calls', { token: b.token })
  assert.equal(history.body.calls.some((c) => c.id === first.call.id || c.id === live.call.id), false)
  cb.close()
})

test('limpar historico tira so as chamadas encerradas', async () => {
  const one = (await api('GET', '/api/admin/calls', { token: adminToken })).body.calls.find((c) => c.state === 'ended')
  const del = await api('DELETE', `/api/admin/calls/${one.id}`, { token: adminToken })
  assert.equal(del.status, 200)

  const cleared = await api('DELETE', '/api/admin/calls', { token: adminToken })
  assert.equal(cleared.status, 200)
  const left = (await api('GET', '/api/admin/calls', { token: adminToken })).body.calls
  assert.equal(left.some((c) => c.state === 'ended'), false)

  assert.equal((await api('DELETE', '/api/admin/calls', { token: maria.token })).status, 403)
})

test('administracao nao exclui a propria conta', async () => {
  const me = await api('GET', '/api/admin/users', { token: adminToken })
  const admin = me.body.users.find((u) => u.isAdmin)
  const res = await api('DELETE', `/api/admin/users/${admin.id}`, { token: adminToken })
  assert.equal(res.status, 409)
  assert.ok(['nao_pode_excluir_a_si', 'ultimo_admin'].includes(res.body.error))
})

test('esqueci a senha: pedido aparece no painel e a senha provisoria entra uma vez', async () => {
  const conv = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Carla'] } })
  const signup = await api('POST', '/api/auth/signup', {
    body: { inviteCode: conv.body.invites[0].code, username: 'carla', displayName: 'Carla', password: 'carla123' },
  })
  const oldToken = signup.body.token
  const carlaId = signup.body.user.id

  // mesma resposta para usuario que existe e que nao existe
  const forgot = await api('POST', '/api/auth/forgot', { body: { username: 'carla' } })
  const ghost = await api('POST', '/api/auth/forgot', { body: { username: 'fantasma' } })
  assert.equal(forgot.status, 200)
  assert.deepEqual(ghost.body, forgot.body)
  await api('POST', '/api/auth/forgot', { body: { username: 'carla' } })

  const overview = await api('GET', '/api/admin/overview', { token: adminToken })
  assert.equal(overview.body.users.passwordResets, 1)
  const listed = await api('GET', '/api/admin/users', { token: adminToken })
  assert.ok(listed.body.users.find((u) => u.id === carlaId).resetRequestedAt)

  const reset = await api('POST', `/api/admin/users/${carlaId}/reset-password`, { token: adminToken })
  assert.equal(reset.status, 200)
  assert.equal(reset.body.user.mustChangePassword, true)
  const temp = reset.body.tempPassword

  // sessao aberta com a senha antiga cai, e a senha antiga nao entra mais
  assert.equal((await api('GET', '/api/auth/me', { token: oldToken })).status, 401)
  const oldLogin = await api('POST', '/api/auth/login', { body: { username: 'carla', password: 'carla123' } })
  assert.equal(oldLogin.status, 401)

  const login = await api('POST', '/api/auth/login', { body: { username: 'carla', password: temp } })
  assert.equal(login.status, 200)
  assert.equal(login.body.user.mustChangePassword, true)

  const after = await api('GET', '/api/admin/overview', { token: adminToken })
  assert.equal(after.body.users.passwordResets, 0)

  const change = await api('POST', '/api/auth/password', {
    token: login.body.token,
    body: { currentPassword: temp, newPassword: 'carla-nova' },
  })
  assert.equal(change.status, 200)
  assert.equal(change.body.user.mustChangePassword, false)
  assert.equal((await api('GET', '/api/auth/me', { token: login.body.token })).status, 401)
  assert.equal((await api('GET', '/api/auth/me', { token: change.body.token })).status, 200)

  const fresh = await api('POST', '/api/auth/login', { body: { username: 'carla', password: 'carla-nova' } })
  assert.equal(fresh.status, 200)
})

test('troca de senha exige a senha atual', async () => {
  const login = await api('POST', '/api/auth/login', { body: { username: 'joao', password: 'joao1234' } })
  const res = await api('POST', '/api/auth/password', {
    token: login.body.token,
    body: { currentPassword: 'errada', newPassword: 'outra-senha' },
  })
  assert.equal(res.status, 401)
})

test('usuario comum nao redefine senha de ninguem', async () => {
  const res = await api('POST', `/api/admin/users/${maria.id}/reset-password`, { token: maria.token })
  assert.equal(res.status, 403)
})

async function putAvatar(token, bytes, type = 'image/jpeg') {
  const res = await fetch(base + '/api/me/avatar', {
    method: 'PUT',
    headers: { 'content-type': type, authorization: `Bearer ${token}` },
    body: bytes,
  })
  return { status: res.status, body: await res.json().catch(() => ({})) }
}

test('foto de perfil: envia, aparece para o contato e sai', async () => {
  const jpeg = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.alloc(200, 7), Buffer.from([0xff, 0xd9])])
  const up = await putAvatar(maria.token, jpeg)
  assert.equal(up.status, 200)
  assert.ok(up.body.user.avatarVersion)

  const joaoLogin = await api('POST', '/api/auth/login', { body: { username: 'joao', password: 'joao1234' } })
  const contacts = await api('GET', '/api/contacts', { token: joaoLogin.body.token })
  const asContact = contacts.body.contacts.find((c) => c.id === maria.id)
  if (asContact) assert.equal(asContact.avatarVersion, up.body.user.avatarVersion)

  const img = await fetch(`${base}/api/users/${maria.id}/avatar`, { headers: { authorization: `Bearer ${joaoLogin.body.token}` } })
  assert.equal(img.status, 200)
  assert.equal(img.headers.get('content-type'), 'image/jpeg')
  assert.deepEqual(Buffer.from(await img.arrayBuffer()), jpeg)

  const del = await api('DELETE', '/api/me/avatar', { token: maria.token })
  assert.equal(del.body.user.avatarVersion, null)
  const gone = await fetch(`${base}/api/users/${maria.id}/avatar`, { headers: { authorization: `Bearer ${maria.token}` } })
  assert.equal(gone.status, 404)
})

test('foto que nao e imagem ou grande demais e recusada', async () => {
  assert.equal((await putAvatar(maria.token, Buffer.from('<script>alert(1)</script>'), 'image/png')).status, 415)
  const huge = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.alloc(600 * 1024)])
  assert.equal((await putAvatar(maria.token, huge)).status, 413)
})

test('convite usado ou cancelado sai da lista; disponivel nao', async () => {
  const conv = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Remover A', 'Remover B', 'Remover C'] } })
  const [usado, cancelado, livre] = conv.body.invites

  const signup = await api('POST', '/api/auth/signup', {
    body: { inviteCode: usado.code, username: 'removea', displayName: 'Remover A', password: 'senha123' },
  })
  await api('POST', `/api/admin/invites/${cancelado.id}/revoke`, { token: adminToken })

  const blocked = await api('DELETE', `/api/admin/invites/${livre.id}`, { token: adminToken })
  assert.equal(blocked.status, 409)
  assert.equal(blocked.body.error, 'invite_still_available')

  assert.equal((await api('DELETE', `/api/admin/invites/${usado.id}`, { token: adminToken })).status, 200)
  assert.equal((await api('DELETE', `/api/admin/invites/${cancelado.id}`, { token: adminToken })).status, 200)

  const list = await api('GET', '/api/admin/invites', { token: adminToken })
  const codes = list.body.invites.map((i) => i.code)
  assert.equal(codes.includes(usado.code), false)
  assert.equal(codes.includes(cancelado.code), false)
  assert.equal(codes.includes(livre.code), true)

  // a conta que nasceu do convite removido continua entrando
  const login = await api('POST', '/api/auth/login', { body: { username: 'removea', password: 'senha123' } })
  assert.equal(login.status, 200)
  const users = await api('GET', '/api/admin/users', { token: adminToken })
  assert.equal(users.body.users.find((u) => u.id === signup.body.user.id).inviteCode, null)

  assert.equal((await api('DELETE', `/api/admin/invites/${livre.id}`, { token: maria.token })).status, 403)
})

test('quem conecta aparece online para os outros, e sai depois de cair', async () => {
  const watcher = new Client(maria.token)
  const hello = await watcher.connect()
  assert.ok(Array.isArray(hello.online))

  const login = await api('POST', '/api/auth/login', { body: { username: 'joao', password: 'joao1234' } })
  const joaoClient = new Client(login.body.token)
  await joaoClient.connect()
  await watcher.waitFor('presence', { match: (m) => m.userId === joao.id && m.online === true })

  const contacts = await api('GET', '/api/contacts', { token: maria.token })
  assert.equal(contacts.body.contacts.find((c) => c.id === joao.id).online, true)

  joaoClient.close()
  await watcher.waitFor('presence', { match: (m) => m.userId === joao.id && m.online === false })
  watcher.close()
})

test('contato e pedido: so entra na lista quando o outro aceita', async () => {
  const conv = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Req A', 'Req B', 'Req C'] } })
  const mk = async (i, username) => {
    const r = await api('POST', '/api/auth/signup', {
      body: { inviteCode: conv.body.invites[i].code, username, displayName: username.toUpperCase(), password: 'senha123' },
    })
    return { id: r.body.user.id, token: r.body.token }
  }
  const a = await mk(0, 'reqa')
  const b = await mk(1, 'reqb')
  const c = await mk(2, 'reqc')
  const cb = new Client(b.token)
  await cb.connect()

  const sent = await api('POST', '/api/contacts', { token: a.token, body: { username: 'reqb' } })
  assert.equal(sent.status, 201)
  assert.equal(sent.body.status, 'pending')
  await cb.waitFor('contacts.changed')

  // ainda nao e contato de ninguem, e nao da para ligar
  assert.equal((await api('GET', '/api/contacts', { token: a.token })).body.contacts.length, 0)
  const again = await api('POST', '/api/contacts', { token: a.token, body: { username: 'reqb' } })
  assert.equal(again.status, 409)
  assert.equal(again.body.error, 'request_pending')

  const inbox = await api('GET', '/api/contacts/requests', { token: b.token })
  assert.equal(inbox.body.incoming.length, 1)
  assert.equal(inbox.body.incoming[0].user.username, 'reqa')
  const outbox = await api('GET', '/api/contacts/requests', { token: a.token })
  assert.equal(outbox.body.outgoing[0].user.username, 'reqb')

  // so quem recebeu aceita
  const reqId = inbox.body.incoming[0].id
  assert.equal((await api('POST', `/api/contacts/requests/${reqId}/accept`, { token: a.token })).status, 404)
  assert.equal((await api('POST', `/api/contacts/requests/${reqId}/accept`, { token: b.token })).status, 200)

  const aList = (await api('GET', '/api/contacts', { token: a.token })).body.contacts
  const bList = (await api('GET', '/api/contacts', { token: b.token })).body.contacts
  assert.deepEqual(aList.map((x) => x.id), [b.id])
  assert.deepEqual(bList.map((x) => x.id), [a.id])
  assert.equal((await api('GET', '/api/contacts/requests', { token: b.token })).body.incoming.length, 0)
  const dup = await api('POST', '/api/contacts', { token: a.token, body: { username: 'reqb' } })
  assert.equal(dup.body.error, 'already_contact')

  // recusar apaga o pedido sem criar contato; cancelar e de quem mandou
  await api('POST', '/api/contacts', { token: c.token, body: { username: 'reqa' } })
  const toA = (await api('GET', '/api/contacts/requests', { token: a.token })).body.incoming[0]
  assert.equal((await api('POST', `/api/contacts/requests/${toA.id}/decline`, { token: a.token })).status, 200)
  assert.equal((await api('GET', '/api/contacts', { token: c.token })).body.contacts.length, 0)

  await api('POST', '/api/contacts', { token: c.token, body: { username: 'reqb' } })
  const mine = (await api('GET', '/api/contacts/requests', { token: c.token })).body.outgoing[0]
  assert.equal((await api('DELETE', `/api/contacts/requests/${mine.id}`, { token: b.token })).status, 404)
  assert.equal((await api('DELETE', `/api/contacts/requests/${mine.id}`, { token: c.token })).status, 200)

  // pedido cruzado vira contato na hora
  await api('POST', '/api/contacts', { token: c.token, body: { username: 'reqb' } })
  const cross = await api('POST', '/api/contacts', { token: b.token, body: { username: 'reqc' } })
  assert.equal(cross.status, 200)
  assert.equal(cross.body.status, 'accepted')

  // tirar da lista tira dos dois lados
  await api('DELETE', `/api/contacts/${a.id}`, { token: b.token })
  assert.equal((await api('GET', '/api/contacts', { token: a.token })).body.contacts.some((x) => x.id === b.id), false)
  cb.close()
})

test('remover e bloquear contato', async () => {
  const conv = await api('POST', '/api/admin/invites', { token: adminToken, body: { labels: ['Blq A', 'Blq B'] } })
  const mk = async (i, username) => {
    const r = await api('POST', '/api/auth/signup', {
      body: { inviteCode: conv.body.invites[i].code, username, displayName: username.toUpperCase(), password: 'senha123' },
    })
    return { id: r.body.user.id, token: r.body.token }
  }
  const a = await mk(0, 'blqa')
  const b = await mk(1, 'blqb')
  const friends = async () => {
    await api('POST', '/api/contacts', { token: a.token, body: { username: 'blqb' } })
    await api('POST', '/api/contacts', { token: b.token, body: { username: 'blqa' } })
  }
  const listOf = async (who) => (await api('GET', '/api/contacts', { token: who.token })).body.contacts.map((c) => c.id)

  // remover tira dos dois lados
  await friends()
  assert.deepEqual(await listOf(a), [b.id])
  assert.equal((await api('DELETE', `/api/contacts/${b.id}`, { token: a.token })).status, 200)
  assert.deepEqual(await listOf(b), [])

  // bloquear desfaz o contato e apaga pedido pendente
  await friends()
  await api('POST', '/api/contacts', { token: b.token, body: { username: 'blqa' } }).catch(() => {})
  const blocked = await api('POST', `/api/contacts/${b.id}/block`, { token: a.token })
  assert.equal(blocked.status, 200)
  assert.deepEqual(await listOf(a), [])
  assert.deepEqual(await listOf(b), [])
  assert.deepEqual((await api('GET', '/api/contacts/blocked', { token: a.token })).body.blocked.map((x) => x.id), [b.id])

  // bloqueado nao manda pedido, e nao fica sabendo que foi bloqueio
  const refused = await api('POST', '/api/contacts', { token: b.token, body: { username: 'blqa' } })
  assert.equal(refused.status, 403)
  assert.equal(refused.body.message.includes('bloque'), false)
  // quem bloqueou recebe o motivo
  const mine = await api('POST', '/api/contacts', { token: a.token, body: { username: 'blqb' } })
  assert.equal(mine.body.error, 'you_blocked')

  // desbloquear libera pedido de novo
  assert.equal((await api('DELETE', `/api/contacts/${b.id}/block`, { token: a.token })).status, 200)
  assert.equal((await api('POST', '/api/contacts', { token: b.token, body: { username: 'blqa' } })).status, 201)
})

test('trocar a propria senha encerra o pedido de esqueci a senha', async () => {
  await api('POST', '/api/auth/forgot', { body: { username: 'dona' } })
  const before = await api('GET', '/api/admin/users', { token: adminToken })
  assert.ok(before.body.users.find((u) => u.username === 'dona').resetRequestedAt)

  const changed = await api('POST', '/api/auth/password', {
    token: adminToken,
    body: { currentPassword: 'senha-forte', newPassword: 'senha-forte-2' },
  })
  assert.equal(changed.status, 200)
  adminToken = changed.body.token

  const after = await api('GET', '/api/admin/users', { token: adminToken })
  assert.equal(after.body.users.find((u) => u.username === 'dona').resetRequestedAt, null)
  assert.equal((await api('GET', '/api/admin/overview', { token: adminToken })).body.users.passwordResets, 0)
})
