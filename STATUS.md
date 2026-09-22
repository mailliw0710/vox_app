# Voz — app de ligacao por voz

Relatorio de estado do projeto. O codigo esta em [server/](server/) e [android/](android/).

Data deste relatorio: 22 de setembro de 2026.

---

## 1. O que e

Aplicativo de comunicacao por voz, so ligacao. Sem mensagem de texto e sem
audio gravado, como a cliente pediu de forma explicita. Ligacao individual e
chamada em grupo. Distribuicao por link, fora da Play Store. Android apenas
nesta primeira versao.

Decisoes ja fechadas com a cliente, no chat da Workana:

| Assunto | Decisao |
| --- | --- |
| Plataforma | So Android nesta primeira versao |
| Distribuicao | Link direto, sem loja |
| Entrada no app | Usuario e senha criados pela propria pessoa |
| Controle de acesso | Codigo de convite **individual**, um por pessoa |
| Mensagens | Nenhuma, nem texto nem audio |
| Pagamento | Por etapas, pela Workana |

---

## 2. Estado atual, resumido

| Parte | Estado | Verificado como |
| --- | --- | --- |
| Servidor | Funciona | 18 testes de ponta a ponta passando em 8,5s |
| Painel de administracao | Funciona | Aberto no navegador, convites gerados |
| App Android, debug | Compila e empacota | `BUILD SUCCESSFUL`, APK de 58 MiB |
| App Android, release | Compila com R8 | `BUILD SUCCESSFUL`, APK de 18 MiB |
| App em aparelho real | **Nao testado** | Falta hardware |
| Push com app fechado | **Nao testado** | Falta conta Firebase |
| TURN | **Nao configurado** | Falta servidor coturn |

Tamanho do codigo: 2.078 linhas de JavaScript no servidor, 2.609 de Kotlin no
app.

**Traduzindo:** o motor esta montado e liga na bancada. Nunca andou na rua.

---

## 3. Arquitetura, e por que assim

Quatro decisoes carregam o projeto inteiro.

### 3.1 Quem manda no estado da chamada e o servidor

O app nunca inventa estado local. Toda transicao (tocando, atendida,
encerrada) vira uma linha em `call_events`, numerada em sequencia. Quando o
app reconecta depois de uma queda de rede, ele manda `sync` e o servidor
devolve a verdade.

Sem isso aparece o problema classico: chamada fantasma tocando do lado de quem
ja desligou, porque o celular perdeu o evento enquanto estava sem sinal.

Existe teste para isso: *estado da chamada sobrevive a queda de conexao*.

### 3.2 Idempotencia em toda acao

Atender, recusar, desligar e iniciar levam um `clientEventId`. O banco tem
`UNIQUE (call_id, client_event_id)`. Reenviar o mesmo evento depois de uma
queda nao duplica nada, nao cria chamada repetida, nao quebra.

Isso importa porque rede movel reenvia sozinha o tempo todo.

### 3.3 Convite individual, consumido em transacao

O codigo e queimado dentro da **mesma transacao** que cria a conta. Dois
celulares tentando o mesmo codigo ao mesmo tempo: um entra, o outro recebe
erro. Nao e sorte, e o banco garantindo.

- Cancelar convite **antes** do uso bloqueia o cadastro.
- Cancelar **depois** do uso nao existe. A acao ali e desativar o usuario, o
  que derruba o acesso na hora.
- O codigo aceita ser digitado torto. `abcd efgh` minusculo e sem hifen
  funciona igual a `ABCD-EFGH`, porque a pessoa vai errar.

### 3.4 Servico de terceiro fica atras de uma camada

O push do Google e falado so por [server/src/push.js](server/src/push.js).
O resto do servidor nunca fala com o Google direto. Push que falha nao quebra
a chamada, apenas nao acorda o aparelho. Token morto e limpo do banco sozinho.

Mesmo raciocinio para o TURN: o app recebe uma credencial temporaria que morre
sozinha, nunca o segredo do servidor.

---

## 4. Servidor, detalhado

Node.js 24, Express 5, WebSocket via `ws`, SQLite nativo do Node. Duas
dependencias externas ao todo.

### 4.1 Arquivos

| Arquivo | Linhas | Papel |
| --- | --- | --- |
| [calls.js](server/src/calls.js) | 328 | Maquina de estados da chamada |
| [signaling.js](server/src/signaling.js) | 284 | Hub WebSocket, repasse de SDP e ICE |
| [repo.js](server/src/repo.js) | 254 | Usuarios, convites, contatos, aparelhos |
| [push.js](server/src/push.js) | 149 | FCM HTTP v1, isolado |
| [db.js](server/src/db.js) | 142 | Esquema e transacoes |
| [routes/admin.js](server/src/routes/admin.js) | 91 | API do painel |
| [crypto.js](server/src/crypto.js) | 73 | Senha, token, codigo de convite |
| [routes/auth.js](server/src/routes/auth.js) | 72 | Cadastro, login, aparelho |
| [config.js](server/src/config.js) | 71 | Configuracao e avisos de partida |
| [middleware.js](server/src/middleware.js) | 54 | Autenticacao, erros, limite por IP |
| [routes/contacts.js](server/src/routes/contacts.js) | 47 | Contatos, historico, qualidade |
| [ice.js](server/src/ice.js) | 22 | Credencial temporaria de TURN |
| [public/index.html](server/public/index.html) | 259 | Painel de administracao |

### 4.2 Banco de dados

Oito tabelas: `users`, `invite_codes`, `devices`, `contacts`, `calls`,
`call_participants`, `call_events`, `call_stats`.

A que mais importa e `call_events`. Ela e o historico auditavel: se um dia a
cliente precisar saber o que aconteceu numa chamada especifica, esta ali, com
ordem e horario.

### 4.3 Maquina de estados

```
tocando ──── atendida ──── encerrada
   │                          ▲
   └──────────────────────────┘
      (recusada, ocupado, cancelada, sem resposta)
```

Transicao invalida e recusada pelo codigo, nao aceita e corrigida depois.

Uma varredura roda a cada 5 segundos e encerra chamadas tocando ha tempo
demais, marcando os participantes como perdida.

### 4.4 Painel de administracao

Em `/admin`. Feito para quem nao e de tecnologia.

- Escreve os nomes um por linha, sai **um codigo para cada um**
- Botao de copiar codigo
- Cancelar convite nao usado
- Quem entrou, com qual convite, quantos aparelhos, se esta online
- Desativar e reativar acesso
- Historico de chamadas com duracao, motivo do fim e qualidade medida

### 4.5 Qualidade medida, nao adivinhada

O app manda perda de pacote, jitter e tempo de ida e volta a cada 5 segundos.
O painel mostra por chamada.

Quando alguem reclamar que a voz picotou, existe numero para olhar em vez de
achismo.

### 4.6 Testes

18 testes, subindo servidor de verdade e dois clientes WebSocket de verdade.
Rodar com `npm test`.

Cobrem:

1. Login da administracao e resposta do painel
2. Senha errada recusada
3. Um convite gerado por pessoa, codigos diferentes
4. Convite individual serve **uma vez so**
5. Codigo digitado minusculo e sem hifen ainda funciona
6. Codigo inventado recusado
7. Convite cancelado antes do uso nao cadastra
8. So liga para quem esta na lista
9. Ciclo completo: toca, atende, desliga
10. Repasse de SDP recusado para quem nao esta na chamada
11. Chamada nao atendida vira perdida sozinha
12. Estado sobrevive a queda de conexao
13. Grupo respeita o limite configurado
14. Acesso desativado nao entra e nao recebe chamada
15. Qualidade medida aparece no historico
16. Painel lista chamadas com qualidade
17. Usuario comum nao entra na area de administracao
18. Sem token o WebSocket e fechado

---

## 5. Aplicativo Android, detalhado

Kotlin, Jetpack Compose, WebRTC, minSdk 26, targetSdk 35.

### 5.1 Arquivos

| Arquivo | Linhas | Papel |
| --- | --- | --- |
| [CallEngine.kt](android/app/src/main/java/br/com/voz/call/CallEngine.kt) | 313 | WebRTC em malha, uma conexao por participante |
| [SignalingClient.kt](android/app/src/main/java/br/com/voz/net/SignalingClient.kt) | 302 | WebSocket com reconexao propria |
| [CallScreens.kt](android/app/src/main/java/br/com/voz/ui/CallScreens.kt) | 277 | Tela de chamada recebida e em andamento |
| [CallManager.kt](android/app/src/main/java/br/com/voz/call/CallManager.kt) | 261 | Cola entre sinalizacao, midia e o Android |
| [HomeScreen.kt](android/app/src/main/java/br/com/voz/ui/HomeScreen.kt) | 226 | Contatos, ligar, selecao para grupo |
| [VozConnectionService.kt](android/app/src/main/java/br/com/voz/call/VozConnectionService.kt) | 171 | Telecom self-managed |
| [MainActivity.kt](android/app/src/main/java/br/com/voz/ui/MainActivity.kt) | 145 | Navegacao, permissoes, aviso de bateria |
| [AuthScreen.kt](android/app/src/main/java/br/com/voz/ui/AuthScreen.kt) | 144 | Cadastro por convite e login |
| [CallForegroundService.kt](android/app/src/main/java/br/com/voz/call/CallForegroundService.kt) | 114 | Servico em primeiro plano tipo chamada |
| [WebRtcFactory.kt](android/app/src/main/java/br/com/voz/call/WebRtcFactory.kt) | 93 | Fabrica do WebRTC, eco e ruido em hardware |
| [AudioRouter.kt](android/app/src/main/java/br/com/voz/call/AudioRouter.kt) | 69 | Fone, viva voz, foco de audio |
| [VozMessagingService.kt](android/app/src/main/java/br/com/voz/push/VozMessagingService.kt) | 63 | Recebe o push e acorda o app |

### 5.2 O que ja esta implementado

- Cadastro com codigo individual, login, sessao guardada
- Lista fechada de contatos: so liga para quem voce adicionou
- Ligacao individual
- Chamada em grupo ate o limite do servidor
- Mudo e viva voz
- Reconexao com espera crescente, e tentativa imediata quando a rede volta
- `sync` ao reconectar, para pegar o estado verdadeiro
- Reinicio de ICE quando a rede troca no meio da conversa
- Servico em primeiro plano do tipo `phoneCall`, exigido pelo Android 14
- Telecom self-managed: a ligacao aparece na tela bloqueada como chamada real
- Tela de chamada recebida por cima do bloqueio
- Push de prioridade alta, com TTL de 45 segundos
- Pedido de isencao de bateria no primeiro uso, com caminho alternativo para
  ROMs que recusam o dialogo direto

### 5.3 Fabricante que mata o app

Xiaomi, Oppo e algumas linhas da Samsung fecham app em segundo plano de forma
agressiva. Quando isso acontece a ligacao **nao toca** e ninguem entende o
motivo. E a causa numero um de reclamacao nesse tipo de app.

O que ja esta feito contra isso: servico em primeiro plano do tipo chamada,
Telecom self-managed, push de prioridade alta e o pedido de isencao de bateria
no primeiro uso.

O que falta: testar em aparelho dessas marcas. Emulador nao reproduz.

### 5.4 Limite do grupo

Hoje o modo e malha: cada participante conecta com cada outro. Isso aguenta
bem ate 4 pessoas, que e o limite configurado.

Acima disso e preciso um SFU, aquele computador no meio que junta as vozes. O
codigo ja esta preparado: quem decide o modo e o servidor, pelo `mediaPlan`,
nao o app. Trocar malha por SFU nao exige APK novo na mao de todo mundo.

---

## 6. Ambiente de build instalado

| Peca | Versao | Onde |
| --- | --- | --- |
| Android SDK | platform 35, build-tools 35.0.0, platform-tools | `%LOCALAPPDATA%\Android\Sdk` |
| Gradle | 8.11.1 | `%LOCALAPPDATA%\Android\tools` |
| JDK | 17 Temurin | Ja existia |
| Node.js | 24.14.1 | Ja existia |

### 6.1 Espelhos de repositorio

Desta maquina o `dl.google.com` resolve para `220.181.174.161` e da read
timeout em cerca de **uma tentativa a cada tres**. O Gradle desabilita o
repositorio inteiro no primeiro erro, entao uma falha derrubava o build todo.

A correcao ficou em configuracao **local**, fora do projeto:

- `~/.gradle/init.d/mirrors.gradle.kts` poe espelhos Aliyun na frente
- `~/.gradle/gradle.properties` ajusta timeout e numero de tentativas

Quem clonar o projeto em outra rede nao herda espelho nenhum.

**Suspeita:** esta maquina esta com Astrill VPN ativo, o que provavelmente
explica o roteamento estranho. Desligar o VPN ou por o Gradle em split tunnel
talvez dispense os espelhos.

---

## 7. Problemas encontrados e corrigidos

### 7.1 No servidor

**Processo nao encerrava depois dos testes.** A suite terminava mas o Node
ficava pendurado, porque sockets abertos impediam o `server.close()` de
completar. Corrigido no teardown.

### 7.2 No app, so apareceram quando o compilador rodou

**28 erros de compilacao**, todos de assinatura, nenhum de logica:

- **9** — usei `= Log.e(...)` como corpo de expressao em metodos que devem
  devolver `Unit`, e `Log.e` devolve `Int`. Um deles cascateou, porque o
  observador anonimo herdava a assinatura errada.
- **19** — `encodeToString(value)` e `decodeFromJsonElement(element)`
  reificados precisam de import proprio. Sem ele o compilador resolve para a
  sobrecarga de dois argumentos. Troquei por serializers explicitos.

### 7.3 Dois bugs de verdade, pegos na build de release

**Permissao de microfone poderia falhar em silencio.** O `firebase-messaging`
arrasta `androidx.fragment:1.1.0` por baixo do `play-services-basement`. Essa
versao nao chama `super.onRequestPermissionsResult()`. O app nao usa fragment
em lugar nenhum, mas herdava o bug. Rastreado com `dependencyInsight` antes de
corrigir, para nao mexer as cegas.

**Serializers sumindo do APK final.** As regras de ProGuard mantinham os
membros das classes `@Serializable`, mas nao as classes `$$serializer` que o
compilador gera. No APK de release havia **zero** delas. A falha so apareceria
na primeira chamada ao servidor, com o app ja instalado no celular da pessoa.
Com a regra oficial do kotlinx.serialization, o dex agora traz as 20, numero
exato de classes `@Serializable` do projeto.

### 7.4 Melhorias que nasceram desses problemas

**Plugin do Firebase resolvido a toa.** Ele era baixado em toda build, mesmo
sem `google-services.json`. Movido para o buildscript da raiz, condicionado ao
arquivo existir.

**Tamanho do APK.** Distribuicao por link entrega o arquivo inteiro para todo
mundo, sem a separacao por aparelho que a loja faria. A build de release passou
a descartar `x86` e `x86_64`, que so servem para emulador.

| Build | Tamanho | Arquiteturas |
| --- | --- | --- |
| debug | 58 MiB | arm64-v8a, armeabi-v7a, x86, x86_64 |
| release | **18 MiB** | arm64-v8a, armeabi-v7a |

O peso e o WebRTC nativo, 11 MiB so de `libjingle_peerconnection_so` em arm64.

---

## 8. O que falta

### 8.1 Depende da cliente

| O que | Por que so ela pode |
| --- | --- |
| Conta do Firebase | E do Google dela. Gera o `google-services.json` e o JSON da conta de servico |
| VPS e dominio | Contratacao em nome dela, como combinado |
| Dois celulares Android | Para o teste que realmente importa |
| Nome e icone do app | Hoje esta com um icone provisorio |

### 8.2 Depende de hardware

1. **Rodar em aparelho real de marcas diferentes.** Xiaomi, Oppo e Samsung. E
   aqui que a chamada some, e nada disso foi exercitado ainda.
2. **Medir quanto trafego passa por TURN.** A conta mensal do servidor de apoio
   depende desse numero, e hoje ele e estimativa.

### 8.3 Trabalho de codigo que resta

1. **Subir coturn** e ligar `TURN_URLS` e `TURN_SECRET`.
2. **Adaptador de SFU**, se a chamada em grupo passar de 4 pessoas. A interface
   ja existe, falta a implementacao.
3. **Tela de historico dentro do app.** O dado ja existe e a API ja responde,
   falta so a tela.
4. **Chave de assinatura no nome da cliente.** Hoje a build de release cai para
   a assinatura de debug e avisa, de proposito, para ninguem gerar sem querer
   um APK com chave errada e perder a linha de atualizacao.

### 8.4 Proximo passo imediato

Liberar a porta 8080 no firewall do Windows e gerar um APK apontando para
`http://172.20.1.34:8080`, que e o IP desta maquina na rede local. Assim os
dois celulares conseguem falar com o servidor e o teste real comeca.

---

## 9. Custo mensal estimado

| Item | Custo | Observacao |
| --- | --- | --- |
| Servidor de sinalizacao | 5 a 10 dolares por mes | Nao carrega voz, so avisa quem esta chamando quem |
| TURN | Variavel | So entra em parte das ligacoes. Voz gasta menos de 1 MB por minuto |
| SFU | Zero no comeco | Cabe no mesmo servidor enquanto o grupo for pequeno |
| Dominio | Cerca de 15 dolares por ano | |
| Push (FCM) | Zero | |
| Loja | Zero | Nao tem loja |

Com poucas dezenas de pessoas: **10 a 20 dolares por mes**. Com centenas
conversando todo dia: **40 a 60**.

Esses numeros so deixam de ser estimativa depois do item 8.2.2.

---

## 10. Limites honestos

1. **Qualidade final depende da rede do usuario.** Nenhum app resolve isso.
2. **Grupo acima de 4 pessoas precisa de SFU**, que e custo mensal adicional.
3. **iOS nao existe nesta versao.** E nao da para distribuir por link no iOS de
   forma aberta: fora da App Store sobram TestFlight, que expira a cada 90
   dias, ou distribuicao ad hoc limitada a 100 aparelhos cadastrados um a um.
4. **Sem loja nao existe atualizacao automatica.** Por isso o app precisa da
   verificacao de versao apontando para o mesmo link, que ainda nao esta feita.
5. **Play Protect mostra aviso** na instalacao por fora da loja, e o usuario
   precisa liberar na mao.

---

## 11. Como rodar

### Servidor

```bash
cd server
npm install
node scripts/bootstrap-admin.js dona "uma senha boa" "Administracao"
npm start
```

Painel em `http://localhost:8080/admin`.

Testes com `npm test`.

### App

```bash
cd android
gradle assembleDebug     # APK em app/build/outputs/apk/debug/
gradle assembleRelease   # APK em app/build/outputs/apk/release/
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Antes de gerar o APK que vai no link, ajustar `voz.server.release` em
`android/gradle.properties`.

Detalhes de configuracao, TURN, assinatura e Firebase estao no
[README do projeto](README.md).
