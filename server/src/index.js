import http from 'node:http'
import { createApp } from './app.js'
import { initSignaling } from './signaling.js'
import { config, configWarnings } from './config.js'

const server = http.createServer(createApp())
const wss = initSignaling(server)

server.listen(config.port, () => {
  console.log(`[voz] servidor no ar em http://localhost:${config.port}`)
  console.log(`[voz] painel de administracao em http://localhost:${config.port}/admin`)
  for (const warning of configWarnings()) console.warn(`[voz] aviso: ${warning}`)
})

function shutdown(signal) {
  console.log(`[voz] ${signal} recebido, encerrando`)
  wss.close()
  server.close(() => process.exit(0))
  setTimeout(() => process.exit(0), 5000).unref()
}

process.on('SIGINT', () => shutdown('SIGINT'))
process.on('SIGTERM', () => shutdown('SIGTERM'))
