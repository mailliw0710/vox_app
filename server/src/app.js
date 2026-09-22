import express from 'express'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { authRouter } from './routes/auth.js'
import { appRouter } from './routes/contacts.js'
import { adminRouter } from './routes/admin.js'
import { errorHandler } from './middleware.js'
import { config } from './config.js'
import { pushEnabled } from './push.js'

const here = path.dirname(fileURLToPath(import.meta.url))

export function createApp() {
  const app = express()
  app.set('trust proxy', 1)
  app.use(express.json({ limit: '128kb' }))

  app.get('/health', (_req, res) => {
    res.json({
      ok: true,
      mediaMode: config.mediaMode,
      pushEnabled: pushEnabled(),
      turnConfigured: Boolean(config.turnUrls.length && config.turnSecret),
    })
  })

  app.use('/api/auth', authRouter)
  app.use('/api', appRouter)
  app.use('/api/admin', adminRouter)

  app.use('/admin', express.static(path.join(here, '..', 'public')))
  app.get('/', (_req, res) => res.redirect('/admin'))

  app.use(errorHandler)
  return app
}
