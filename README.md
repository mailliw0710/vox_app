# Voz

App de ligacao por voz, sem mensagem de texto e sem audio gravado. Ligacao
individual e chamada em grupo. Distribuicao por link, fora da loja. Android.

Este arquivo e o manual de uso. Para o estado do projeto, o que ja foi feito e
o que falta, veja [STATUS.md](STATUS.md).

O projeto tem duas metades:

- `server/` — sinalizacao, convites individuais, contas, maquina de estados da
  chamada, historico auditavel e painel de administracao. Roda hoje, com testes.
- `android/` — o aplicativo. Compila em debug e em release, com R8 ligado.
  Ainda nao rodou em aparelho nenhum.

---

## Decisoes que valem para os dois lados

**Quem manda no estado da chamada e o servidor.** O app nunca inventa estado
local. Toda transicao vira uma linha em `call_events`, com numero de sequencia,
e o app reconcilia pelo `sync` quando reconecta. Sem isso sobra chamada
fantasma tocando do lado de quem ja desligou.

**Idempotencia em toda acao.** `clientEventId` vai junto em atender, recusar,
desligar e iniciar. Reenvio depois de queda de rede nao duplica evento nem cria
chamada repetida. O `UNIQUE (call_id, client_event_id)` no banco e quem garante.

**Convite individual.** Um codigo por pessoa, consumido de uma vez so dentro da
mesma transacao que cria a conta. Cancelar antes do uso bloqueia o cadastro.
Depois do uso, a acao e desativar o usuario, e isso derruba o acesso na hora.

**Servico de terceiro fica atras de uma camada.** O push do Google e falado so
por `src/push.js`. Push que falha nao quebra a chamada, apenas nao acorda o
aparelho. O mesmo vale para o TURN, que so entra via credencial temporaria.

**Qualidade e medida, nao adivinhada.** O app manda perda, jitter e tempo de
ida e volta a cada cinco segundos, e o painel mostra isso por chamada. Quando
alguem reclamar de voz picotada, existe numero para olhar.

---

## Servidor

### Rodar

```bash
cd server
npm install
cp .env.example .env          # ajuste o que precisar
node scripts/bootstrap-admin.js dona "uma senha boa" "Administracao"
npm start
```

Painel em `http://localhost:8080/admin`.

### Testes

```bash
npm test
```

16 testes de ponta a ponta, subindo servidor de verdade e dois clientes
WebSocket de verdade. Cobrem convite de uso unico, codigo cancelado, codigo
digitado torto, lista fechada de contatos, ciclo completo da ligacao, repasse
de SDP recusado para quem nao esta na chamada, chamada perdida por tempo,
sobrevivencia do estado a uma queda de conexao, limite do grupo, acesso
desativado e a gravacao das amostras de qualidade.

### O que o painel faz

Gera convites em leva, um por nome escrito na lista. Copia o codigo. Cancela
convite nao usado. Mostra quem entrou, com qual convite, quantos aparelhos e se
esta online. Desativa e reativa acesso. Lista as chamadas com duracao, motivo do
fim e qualidade medida.

### Configuracao que importa

| Variavel | Para que serve |
| --- | --- |
| `JWT_SECRET` | Obrigatorio em producao. Sem ele os tokens caem a cada restart. |
| `TURN_URLS` e `TURN_SECRET` | Servidor de apoio quando os dois celulares nao se enxergam direto. Sem isso parte das ligacoes entre operadoras diferentes falha. |
| `FCM_SERVICE_ACCOUNT` | Caminho do JSON da conta de servico do Firebase. Vazio significa push desligado. |
| `MAX_GROUP_PARTICIPANTS` | Quantas pessoas cabem na mesma chamada. Ate 4 o modo mesh aguenta. |
| `MEDIA_MODE` | `mesh` hoje. O ramo `sfu` existe como seam em `signaling.js`, ainda sem adaptador. |

### TURN

O servidor emite credencial temporaria no esquema `static-auth-secret` do
coturn. No coturn, o mesmo segredo vai em `static-auth-secret` e
`use-auth-secret` fica ligado. O app nunca recebe o segredo, so um par
usuario/senha que morre sozinho no TTL.

---

## Android

### Ambiente

Instalado nesta maquina, fora do repositorio:

| Peca | Onde |
| --- | --- |
| Android SDK (platform 35, build-tools 35.0.0, platform-tools) | `%LOCALAPPDATA%\Android\Sdk` |
| Gradle 8.11.1 | `%LOCALAPPDATA%\Android\tools\gradle-8.11.1` |
| JDK 17 (Temurin) | ja estava instalado |

O caminho do SDK fica em `android/local.properties`, que e local de cada
maquina e nao vai para o repositorio.

### Espelhos de repositorio

Daqui o `dl.google.com` resolve para um IP com read timeout em cerca de uma
tentativa a cada tres, e o Gradle desabilita o repositorio inteiro no primeiro
erro. A correcao ficou em configuracao local, nao no projeto:

- `~/.gradle/init.d/mirrors.gradle.kts` poe os espelhos Aliyun na frente,
  mantendo `google()` e `mavenCentral()` como reserva
- `~/.gradle/gradle.properties` sobe o timeout para 120s e o numero de
  tentativas para 8

Para desligar, apague os dois arquivos. O `settings.gradle.kts` do projeto
continua apontando so para `google()` e `mavenCentral()`, entao quem clonar em
outra rede nao herda espelho nenhum.

Um detalhe do espelho: ele devolve 502 no marker do plugin
`com.google.gms.google-services`. Isso deixou de importar porque esse plugin
agora so e carregado quando o `google-services.json` existe, via buildscript da
raiz, em vez de ser resolvido em toda build.

### Compilar

```bash
cd android
gradle assembleDebug     # APK em app/build/outputs/apk/debug/
gradle assembleRelease   # APK em app/build/outputs/apk/release/
```

Ajuste `voz.server.debug` e `voz.server.release` em `gradle.properties` antes
de gerar o APK que vai no link.

### Tamanho do APK

| Build | Tamanho | Arquiteturas |
| --- | --- | --- |
| debug | 58 MiB | arm64-v8a, armeabi-v7a, x86, x86_64 |
| release | 18 MiB | arm64-v8a, armeabi-v7a |

O peso e o codigo nativo do WebRTC, 11 MiB so de `libjingle_peerconnection_so`
em arm64. Como a distribuicao e por link, sem a entrega por aparelho que a loja
faria, cada pessoa baixaria o arquivo inteiro. Por isso a release descarta
`x86` e `x86_64`, que so servem para emulador, e continua sendo um arquivo so,
sem obrigar a cliente a escolher qual APK mandar para quem.

### Duas coisas que so apareceram compilando

O `firebase-messaging` arrasta `androidx.fragment:1.1.0` por baixo do
`play-services-basement`. Essa versao nao chama
`super.onRequestPermissionsResult`, o que quebraria o pedido de permissao do
microfone em runtime. O app nao usa fragment em lugar nenhum, entao a correcao
foi so forcar uma versao corrigida em `app/build.gradle.kts`.

As regras de ProGuard originais mantinham os membros das classes
`@Serializable` mas nao as classes `$$serializer` que o compilador gera. No APK
de release elas sumiam, e a falha so apareceria na primeira chamada ao
servidor, com o app ja instalado. A regra oficial do kotlinx.serialization esta
agora em `app/proguard-rules.pro`, e o dex de release traz as 20 classes.

### Push

Coloque o `google-services.json` do Firebase em `android/app/`. Sem ele o app
compila e roda igual, so nao recebe chamada com o processo morto, e
`BuildConfig.PUSH_ENABLED` fica falso.

### Assinatura

A chave fica com a cliente desde o primeiro dia. Passe os caminhos em
`~/.gradle/gradle.properties`:

```
voz.keystore=C:/caminho/voz.jks
voz.keystore.password=...
voz.key.alias=voz
voz.key.password=...
```

Sem essas propriedades a build de release cai para a assinatura de debug e
avisa, em vez de quebrar. Isso e proposital para ninguem gerar sem querer um
APK assinado com chave errada e perder a linha de atualizacao.

### O que o app ja faz

Cadastro com codigo individual, login, lista fechada de contatos, ligacao
individual, chamada em grupo ate o limite do servidor, mudo, viva voz,
reconexao com espera crescente, `sync` ao voltar de queda, reinicio de ICE
quando a rede troca no meio da conversa, servico em primeiro plano do tipo
chamada, integracao com o Telecom em modo self-managed para a ligacao aparecer
na tela bloqueada, tela de chamada recebida por cima do bloqueio, push de
prioridade alta e pedido de isencao de bateria no primeiro uso.

---

## O que falta, em ordem

1. Rodar em aparelho real de marcas diferentes. Xiaomi, Oppo e Samsung sao os
   que matam app em segundo plano, e e ali que a chamada some. O codigo compila,
   mas nada disso foi exercitado em hardware ainda.
2. Subir coturn e medir quantas ligacoes de fato passam por relay. A conta do
   servidor de apoio depende desse numero.
3. Firebase criado no nome da cliente, `google-services.json` no app e conta de
   servico no servidor.
4. Adaptador de SFU, se a chamada em grupo passar de quatro pessoas.
5. Tela de historico de chamadas dentro do app (o dado ja existe, falta a tela).
