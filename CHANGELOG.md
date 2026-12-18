# Historico de versoes

O que mudou em cada versao do Voz, do app e do servidor. Para operar o servidor
veja [DEPLOY.md](DEPLOY.md); para o estado geral do projeto, [STATUS.md](STATUS.md).

O APK de cada versao e publicado em `https://cuteanne.tech/baixar/voz-<versao>.apk`.
O link `https://cuteanne.tech/baixar/voz.apk` sempre entrega a mais nova.

| Versao | versionCode | Data | Resumo |
| --- | --- | --- | --- |
| 0.6.8 | 17 | 18/12/2026 | Viva-voz funciona tambem em quem recebe a ligacao |
| 0.6.7 | 16 | 17/12/2026 | Atender confiavel ao ser acordado pelo push, desligar visivel, sala de grupo com senha |
| 0.6.6 | 15 | 16/12/2026 | Chamada de tres ou mais corrigida, assinada com a chave definitiva |
| 0.6.3 | 12 | 16/12/2026 | Todo mundo ouve quem entra por ultimo na chamada em grupo |
| 0.6.2 | 11 | 24/09/2026 | Som dos dois lados na ligacao, toque e tom de chamando |
| 0.6.1 | 10 | 24/09/2026 | Remover e bloquear contato |
| 0.6.0 | 9 | 24/09/2026 | Pedido de contato com aceite, presenca so com a bolinha |
| 0.5.1 | 8 | 24/09/2026 | Online/offline nos contatos, icone de mudo em cada pessoa na chamada |
| 0.5.0 | 7 | 24/09/2026 | Visual novo, foto nas chamadas, foto de perfil corrigida |
| 0.4.1 | 6 | 24/09/2026 | Fim do "Reconectando" infinito, sair volta para o login |
| 0.4.0 | 5 | 24/09/2026 | Grupos: salas de voz abertas |
| 0.3.0 | 4 | 24/09/2026 | Chamada em grupo de ate 50 pessoas pelo LiveKit |
| 0.2.0 | 3 | 23/09/2026 | Esqueci a senha, foto de perfil, cadastro volta para o login |
| 0.1.1 | 2 | 23/09/2026 | Primeira versao publicada |

---

## 0.6.8 — Viva-voz tambem em quem recebe a ligacao

### App

- **Viva-voz nao pegava em quem recebia a ligacao.** Quem ligava conseguia por
  no viva-voz, mas quem atendia nao — o som ficava preso no fone. O toque da
  chamada recebida (um `Ringtone`) era parado por uma rotina separada no mesmo
  instante em que o app fixava a saida de audio ao atender; essa parada roubava
  a rota logo depois e o viva-voz nao tinha como vencer. Em quem liga o tom de
  "chamando" ja era no canal de voz, por isso la funcionava. Agora o toque para
  **antes** de a saida ser fixada, acabando com a disputa. De quebra, quando o
  Android recusa a troca de saida pelo caminho novo, o app volta a usar o
  caminho antigo em vez de ficar calado.

---

## 0.6.7 — Atender confiavel, desligar sempre a mao, salas com senha

### App

- **Atender parava de funcionar quando a chamada chegava com o app dormindo.**
  O aparelho aceso pelo push mostrava a tela da chamada antes de o socket
  conectar; um toque em **Atender** nesse instante caia no vazio e a chamada
  ficava tocando para sempre — so desligar e ligar de novo resolvia. Agora as
  acoes do usuario (atender, recusar, desligar, ligar, entrar no grupo) esperam
  o socket abrir e saem assim que ele conecta, sem se perder. Como cada uma
  carrega um identificador proprio, reenviar nunca duplica a acao.
- **Botao de desligar sempre visivel.** A notificacao da chamada em andamento
  agora usa o estilo de chamada do proprio Android: um botao vermelho de
  desligar bem grande, que aparece na tela bloqueada e no alto da gaveta de
  notificacoes. Antes, quando uma ligacao de outro app (celular, WhatsApp)
  tomava a tela, a pessoa voltava para o Voz e nao achava como desligar.
- **Sala de grupo com senha.** Quem criou o grupo e a administracao podem por
  uma senha na sala. A partir dai, so quem souber a senha entra; quem criou e a
  administracao continuam entrando direto. A senha pode ser trocada ou removida
  a qualquer momento, e grupos protegidos aparecem marcados com "com senha".

### Servidor

- **Suporte a senha de sala.** Nova coluna opcional de senha nos grupos (sala
  sem senha continua aberta, como antes), rota para o dono ou a administracao
  definir/trocar/remover, e conferencia da senha na entrada da sala. A senha e
  guardada com hash e salt, como a senha das contas, e nunca sai na listagem.

---

## 0.6.6 — Versao publicada com a chave definitiva

Renumeracao para 0.6.6 (versionCode 15) para ficar acima das builds internas
0.6.4 e 0.6.5, geradas em teste em outubro e nunca publicadas. O conteudo do app
e o mesmo da 0.6.3: a correcao da chamada em grupo. A diferenca e a assinatura e
o servidor.

### App

- **Mesmas correcoes da 0.6.3**: numa chamada com tres ou mais pessoas, quem
  atende por ultimo passa a ser ouvido por todos; e o aviso de grupo cheio
  mostra o numero real de pessoas que cabem.
- **Assinatura unificada.** A partir desta versao o APK e sempre assinado com a
  chave de release definitiva (`voz.jks`), entao as proximas atualizacoes
  instalam por cima sem reinstalar. Como a 0.6.2 publicada tinha outra
  assinatura, a subida para a 0.6.6 pede uma reinstalacao unica.

### Servidor

- **Codigo do servidor no VPS atualizado para a versao do repositorio.** O
  servidor vinha rodando arquivos copiados a mao em outubro, anteriores a
  correcao; agora roda o codigo commitado, que inclui a parte de servidor da
  correcao da chamada em grupo (limpeza do convite que fica tocando depois que
  outro ja atendeu, e plano de midia so para quem ja entrou).

---

## 0.6.3 — Todo mundo ouve quem entra por ultimo

### App

- **Chamada em grupo: quem atende por ultimo passa a ser ouvido por todos.** Numa
  chamada com tres ou mais pessoas, quando alguem atendia depois que os outros ja
  estavam conversando, a voz dessa pessoa nao chegava a um dos lados: os dois
  primeiros se ouviam, mas nao ouviam o ultimo a entrar. O convite que ainda
  estava tocando era tratado como atendido e abria o microfone antes da hora, e a
  oferta de conexao se perdia. Agora o convite so entra na chamada depois que a
  pessoa atende de fato. Vale em todos os modos: grupo pequeno em malha e sala de
  grupo pelo servidor (SFU).
- **Aviso de grupo cheio mostra o numero real.** Ao tentar uma chamada maior que
  o limite, o app diz quantas pessoas cabem de verdade, em vez do "gente demais
  para o limite atual" generico.

---

## 0.6.2 — Som dos dois lados e toque

### App

- **Ligacao so de ida corrigida.** Quem ligava mandava a oferta de conexao
  enquanto o outro celular ainda tocava, e ele respondia sem microfone: um lado
  ouvia, o outro nao. Agora a oferta so sai depois que a pessoa atende, e sinal
  que chega antes disso espera o microfone ficar pronto.
- **Toque na chamada recebida.** Toca o toque padrao do celular e vibra,
  respeitando silencioso e vibrar.
- **Tom de chamando para quem liga.** O "tuu... tuu..." toca ate a pessoa
  atender ou a chamada acabar.

---

## 0.6.1 — Remover e bloquear

### App

- Cada contato tem um menu (tres pontinhos) com **Remover contato** e
  **Bloquear**, os dois com confirmacao.
  - **Remover**: voces saem da lista um do outro. Para voltar, e preciso mandar
    um pedido de novo.
  - **Bloquear**: tambem tira da lista dos dois e apaga pedidos pendentes entre
    voces. A pessoa bloqueada nao consegue mais mandar pedido nem ligar, e nao e
    avisada do bloqueio.
- Perfil > **Bloqueados**: lista de quem voce bloqueou, com **Desbloquear**.

### Servidor

- Tabela `blocks`. `POST /api/contacts/:id/block`, `DELETE /api/contacts/:id/block`
  e `GET /api/contacts/blocked`.
- Pedido de quem foi bloqueado e recusado com uma mensagem neutra, sem citar
  bloqueio. Quem bloqueou e avisado que precisa desbloquear para mandar pedido.
- Ligacao individual ja exige contato, entao bloquear corta a ligacao tambem.
  Salas de grupo continuam abertas a todos.

---

## 0.6.0 — Pedido de contato

### App

- **Adicionar contato agora e um pedido**, como pedido de amizade. A pessoa
  recebe o pedido e so vira contato quando aceita; dai cada um aparece na
  lista do outro.
  - Na aba Contatos, "Pedidos recebidos" com **Aceitar** e um X para recusar,
    e "Pedidos enviados" com **Cancelar**.
  - O icone de Contatos na barra de baixo mostra quantos pedidos esperam
    resposta.
  - Tudo atualiza na hora quando a outra pessoa responde.
  - Se as duas pessoas mandam pedido uma para a outra, viram contato na hora.
- **Presenca so com a bolinha**: saiu o texto "Online"/"Offline" da linha de
  baixo; fica a bolinha verde ou cinza no canto da foto.

### Servidor

- Tabela `contact_requests`. `POST /api/contacts` manda o pedido (201) ou,
  com pedido cruzado, ja cria o contato (200).
- `GET /api/contacts/requests`, `POST .../requests/:id/accept`,
  `POST .../requests/:id/decline`, `DELETE .../requests/:id`. Aceitar e recusar
  so quem recebeu; cancelar so quem mandou.
- Contato e dos dois lados: aceitar cria a ligacao nos dois sentidos, e tirar
  da lista tira dos dois.
- Aviso `contacts.changed` pelo socket para as duas pessoas a cada mudanca.
- Contatos que ja existiam antes desta versao continuam como estavam.

### Atencao

- Versoes antigas do app (ate 0.5.1) nao mostram pedidos: quem estiver nelas
  manda o pedido, mas nao ve nem aceita os que recebe. Todo mundo precisa
  atualizar para a 0.6.0.

---

## 0.5.1 — Presenca e mudo

### App

- **Online e offline nos contatos**: bolinha verde (online) ou cinza (offline)
  no canto da foto, e "@usuario · Online" com o icone na linha de baixo. Quem
  esta online aparece primeiro, e o topo da lista diz quantos estao online.
  A mudanca chega na hora, pelo socket, sem recarregar.
- A propria foto na barra de baixo mostra a bolinha conforme a conexao do app.
- **Icone de mudo em cada pessoa na chamada.** Na chamada em grupo, quem esta
  no mudo ganha um selo vermelho com o microfone cortado no canto da foto e a
  legenda "mudo". Na individual, o selo aparece na foto do outro, com o aviso
  "esta com o microfone desligado". O proprio mudo aparece na hora.
- A marca de selecao dos contatos foi para o canto de cima da foto, para nao
  cobrir a bolinha de presenca.

### Servidor

- **Presenca**: o servidor avisa todo mundo online quando alguem conecta ou
  cai (`presence`), e manda a lista inteira no `hello`. Quem cai espera
  8 segundos antes de virar offline, para a bolinha nao piscar a cada troca de
  rede. A lista de contatos da API tambem traz `online`.
- **Mudo**: mensagem `call.mute`. Fica em `call_participants.muted` e vai na
  chamada para todos; quem entra depois ja ve quem esta no mudo. Funciona em
  todos os modos: individual, grupo em malha e sala pelo LiveKit.
- **Administracao exclui qualquer conta**, com ou sem historico. A pessoa sai
  na hora das chamadas ao vivo e o app dela volta para a entrada. As chamadas
  que ela comecou saem do historico; se alguma estiver em andamento com outras
  pessoas, passa para um participante, para ninguem cair.
- **Desativar tambem derruba na hora** (antes o socket ficava aberto ate
  reconectar).
- **Limpar historico de chamadas** no painel: botao "Limpar historico" (todas
  as encerradas) e "Remover" em cada chamada. Chamada em andamento nao sai.
- Corrigido no painel: "Limpar historico" dava "Cannot set properties of
  null" e nao apagava nada (o botao era lido depois da confirmacao, quando o
  navegador ja tinha soltado a referencia). E a qualidade de chamada sem
  medicao aparecia como "perda null%"; agora mostra "sem amostra".

---

## 0.5.0 — Visual novo

### App

- **Visual refeito do zero**, claro e escuro, com a mesma cor azul do painel e
  da pagina de download.
  - Entrada com logo, seletor "Entrar / Tenho convite", campos com icone e
    botao de mostrar a senha.
  - Barra de navegacao embaixo: **Contatos**, **Grupos** e **Perfil**.
  - Contatos com busca, foto ou iniciais coloridas, botao de ligar em cada um
    e marcacao na foto ao selecionar varias pessoas para ligar em grupo.
  - Grupos em cartoes: fotos de quem esta na sala, selo verde "N na sala" e
    botao Entrar em destaque quando tem gente falando.
  - Aviso de conexao discreto, no alto da tela.
- **Foto nas chamadas.**
  - Chamada recebida e individual: foto grande da pessoa, com ondas enquanto
    toca ou conecta.
  - Chamada em grupo: grade com a foto de todo mundo, anel verde em quem esta
    falando, quem ainda esta sendo chamado aparece apagado.
  - Botoes com legenda: Microfone/Mudo, Viva voz, Desligar.
- **Perfil**: o botao de remover a foto virou um X no canto de baixo, a direita,
  da propria foto. Sem foto, o canto mostra uma camera para escolher uma.
  Sair agora pede confirmacao.
- **Corrigido: trocar a foto de perfil nao mostrava a foto nova.** O envio
  funcionava (o servidor recebia e guardava), mas o app continuava mostrando a
  imagem antiga: o estado da imagem sobrevivia a troca de versao e contava como
  "ja tenho foto". Agora cada versao da foto comeca vazia e baixa a sua.
- Nome do arquivo do APK com a versao: `voz-0.5.0.apk`.

### Servidor

- A chamada e a lista de grupos passam a mandar a versao da foto de cada
  participante (`avatarVersion`), para a tela de chamada saber qual foto baixar.
  Versoes antigas do app ignoram o campo.

### Distribuicao

- A pagina `https://cuteanne.tech/baixar` mostra a versao, o tamanho, a data e
  o SHA-256 do APK, lidos de `versao.json`.
- Script `scripts/publicar-apk.sh`: publica com o nome versionado, atualiza
  `voz.apk` e `versao.json`, guarda as 3 ultimas versoes e confere o download.

### Como foi conferido

- As telas novas foram desenhadas em imagem pelo Paparazzi
  (`gradle recordPaparazziDebug`), em claro e escuro, e revisadas antes do APK.
  As imagens ficam em `android/app/src/test/snapshots/images/`.
- Ainda nao testado em aparelho de verdade.

---

## 0.4.1 — Conexao estavel

### App

- **Corrigido: faixa "Reconectando" que nunca saia da tela.** O app abria dois
  sockets ao iniciar (um no inicio, outro no aviso de "rede disponivel" do
  Android). Como todos usavam o mesmo listener, o "fechou" do socket antigo
  mandava reconectar, o que fechava o novo, que mandava reconectar de novo: um
  ciclo a cada 1,5 segundo. Agora cada socket tem o proprio listener, eventos de
  socket substituido sao ignorados, e nao se abre um segundo socket enquanto o
  primeiro esta de pe. Era muito provavelmente a mesma causa do "servidor nao
  conectado" relatado no inicio.
- O app responde ao pedido de fechamento do servidor, em vez de deixar a
  conexao meio aberta.
- **Sair volta para o login, nao para o cadastro.** O aparelho lembra o ultimo
  usuario e abre em "Entrar" com ele preenchido. O cadastro so aparece de cara
  num aparelho onde ninguem entrou ainda.

---

## 0.4.0 — Grupos

### App

- Aba **Grupos**: qualquer pessoa cria um grupo (nome de 1 a 40 caracteres,
  sem repetir). Todo mundo ve todos os grupos, com quantas pessoas estao na
  sala e quem sao.
- **Entrar** leva direto para a sala de voz do grupo, sem tocar para ninguem.
  Da para sair e voltar quando quiser. Ate 50 pessoas por sala.
- So quem criou o grupo, ou a administracao, ve o botao de apagar. Apagar com
  gente dentro derruba a chamada para todos com o aviso "O grupo foi apagado".
- A lista atualiza sozinha quando alguem cria, apaga, entra ou sai.

### Servidor

- Tabela `groups`. A chamada da sala fica em `calls` com `kind = 'room'` e
  `group_id`. Sala de grupo vai sempre pelo LiveKit.
- A sala continua aberta enquanto tiver alguem dentro e fecha quando a ultima
  pessoa sai.
- **Limpeza de quem caiu sem avisar**: a cada 30 segundos o servidor pergunta
  ao LiveKit quem esta conectado de verdade e tira da sala quem sumiu ha mais
  de 45 segundos. Sem isso, um celular que morresse deixaria a sala ocupada
  para sempre. Conferido contra o LiveKit real no VPS.
- Painel: secao **Grupos**, com quem esta na sala e botao de apagar.

---

## 0.3.0 — Chamada em grupo de ate 50 pessoas

### App

- Grupo com mais de 4 pessoas passa pelo LiveKit (SFU): cada celular manda a
  voz uma vez so para o servidor. Ligacao individual e grupo de ate 4
  continuam direto entre os celulares.
- Tela da chamada em grupo com lista rolavel e indicacao de quem esta falando.
- As permissoes de camera e captura de tela que a biblioteca do LiveKit traz
  foram removidas: o app e so de voz.
- **Corrigido**: quem desligava um grupo que continuava com os outros era
  jogado de volta para dentro da chamada.
- **Corrigido**: o modo de audio do aparelho nao voltava ao normal depois da
  chamada.

### Servidor

- LiveKit 1.13.7 instalado no mesmo VPS, como servico `livekit`.
  `https://cuteanne.tech/rtc*` vai para ele; midia em 7881/tcp e 7882/udp.
- O servidor emite o token da sala so para quem ja atendeu, tira da sala quem
  desligou e fecha a sala quando a chamada acaba.
- `MAX_GROUP_PARTICIPANTS=50`, `MESH_MAX_PARTICIPANTS=4`, `MEDIA_MODE=sfu`.
- Teste de carga no VPS: 50 pessoas na mesma sala, 5 falando, 225 de 225
  faixas recebidas, 0% de perda, LiveKit em ~9% de CPU e 180 MB de memoria.

### Observacao

- O APK passou de 19 para 42 MB: carrega duas copias do WebRTC (a da ligacao
  direta e a do LiveKit). Levar a ligacao individual para o LiveKit tambem
  derrubaria para uns 25 MB.

---

## 0.2.0 — Senha, foto e cadastro

### App

- Depois de criar a conta, o app volta para a tela de entrada em vez de entrar
  direto.
- **Esqueci minha senha**: a pessoa pede pelo app; como nao existe e-mail no
  cadastro, o pedido vai para a administracao.
- Senha provisoria: no primeiro acesso com ela, o app so libera depois de a
  pessoa escolher uma senha nova. Troca de senha tambem pelo perfil.
- **Foto de perfil**: escolhida da galeria, recortada e reduzida no proprio
  celular antes de enviar. Aparece na lista de contatos.
- **Corrigido**: sair nao desligava o socket, e o login seguinte ficava sem
  conexao.
- Sessao recusada pelo servidor (senha redefinida, acesso desativado) leva de
  volta para a entrada com o aviso "Sua sessao expirou".

### Servidor

- `POST /api/auth/forgot`: responde igual exista ou nao o usuario.
- Painel: botao **Nova senha** em cada pessoa, que gera uma senha provisoria e
  mostra uma vez so. Quem pediu aparece com a marca "esqueceu a senha".
- Senha trocada ou redefinida derruba na hora as sessoes abertas com a senha
  antiga (`token_version`).
- Foto de perfil guardada no banco, com o tipo conferido pelos primeiros bytes
  (JPEG, PNG ou WebP) e limite de 512 KB.
- Painel: nome e usuario passam a ser escapados antes de ir para a pagina.
  Antes, um nome com codigo HTML rodaria no navegador da administracao.
- Migracao automatica das colunas novas no banco que ja estava no ar.

---

## Painel de administracao (servidor, sem versao de app)

- **Senha da propria administracao.** Antes, a linha da conta de administracao
  nao tinha botao nenhum, e o servidor recusava redefinir a propria senha: um
  "esqueci a senha" mandado pela administracao ficava sem saida.
  - Botao **Minha senha** no topo e **Trocar minha senha** na propria linha.
    Trocar a senha encerra o pedido de "esqueci" que estivesse aberto.
  - Outras contas de administracao ganham os mesmos botoes das demais pessoas
    (o servidor continua impedindo apagar a ultima administracao).
  - Esqueceu de vez e nao consegue entrar: `scripts/reset-password.js` no VPS
    gera uma senha provisoria (veja DEPLOY.md). Entrando com ela, o painel pede
    uma senha nova antes de abrir.
  - Corrigido: qualquer resposta 401 derrubava o painel, inclusive "senha atual
    incorreta" ao trocar a senha. Agora so a sessao invalida derruba.

- **Remover convite** usado, cancelado ou expirado da lista. Convite ainda
  valido precisa ser cancelado antes. A conta criada com o convite continua
  funcionando.
- **Visual novo e responsivo**:
  - Confirmacoes em janela propria, com botao vermelho nas acoes destrutivas,
    no lugar das caixas cinzas do navegador.
  - Senha provisoria em janela propria, com botao Copiar.
  - No celular, cada linha das tabelas vira um cartao e as janelas sobem de
    baixo. Sem rolagem para o lado nem em tela de 360 px.
  - Atalhos para cada secao, avisos coloridos por tipo, botao que gira
    enquanto trabalha, resumo em ambar quando algo precisa de atencao.
  - A atualizacao automatica pausa enquanto uma janela esta aberta.

---

## Pendencias conhecidas

1. **Testar em aparelhos de verdade**, de marcas diferentes, inclusive em dados
   moveis: cadastro, login, ligacao individual, grupo com 5 ou mais pessoas,
   entrar e sair de sala, trocar foto.
2. **Registrar no git.** Nada destas versoes foi commitado; o servidor foi
   atualizado copiando os arquivos. Antes de um `git pull` no VPS, rode
   `git -c safe.directory=/opt/voz checkout -- .` em `/opt/voz`.
3. O relogio deste computador esta cerca de 1 minuto adiantado. Nao afeta o
   app, mas atrapalha testes de carga feitos daqui.
