// Senha provisoria direto no servidor, para quando nao da para usar o painel:
// a unica conta de administracao esqueceu a senha e nao consegue entrar.
// A senha atual deixa de valer na hora, e no primeiro acesso (app ou painel)
// a pessoa escolhe uma senha nova.
//
// Uso, no VPS:
//   cd /opt/voz/server && sudo -u voz node scripts/reset-password.js <usuario>
import { findUserByUsername, resetPassword } from '../src/repo.js'

const [username] = process.argv.slice(2)
if (!username) {
  console.error('Uso: node scripts/reset-password.js <usuario>')
  process.exit(1)
}

const user = findUserByUsername(username)
if (!user) {
  console.error(`Nao existe usuario chamado ${username}.`)
  process.exit(1)
}

const { tempPassword } = resetPassword(user.id)
console.log(`Senha provisoria de ${user.display_name} (${user.username}): ${tempPassword}`)
console.log('No primeiro acesso sera pedida uma senha nova.')
