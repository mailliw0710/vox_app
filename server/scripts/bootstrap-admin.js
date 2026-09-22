// Cria a conta de administracao. Roda uma vez, no primeiro deploy.
// Uso: node scripts/bootstrap-admin.js <usuario> <senha> "<nome para mostrar>"
import { createAdmin, findUserByUsername } from '../src/repo.js'

const [username, password, displayName] = process.argv.slice(2)

if (!username || !password) {
  console.error('Uso: node scripts/bootstrap-admin.js <usuario> <senha> "<nome>"')
  process.exit(1)
}

if (findUserByUsername(username)) {
  console.error(`Ja existe um usuario chamado ${username}.`)
  process.exit(1)
}

const admin = createAdmin({ username, password, displayName: displayName || username })
console.log('Administracao criada:', admin)
