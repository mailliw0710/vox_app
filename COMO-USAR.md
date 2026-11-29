# Como usar o Voz

Manual de uso, em duas partes: a primeira para quem vai usar o aplicativo no
celular, a segunda para quem cuida da administracao pelo painel.

---

# Parte 1 — Para quem vai usar

## 1. Instalar o aplicativo

Abra no celular:

```
https://cuteanne.tech/baixar
```

Toque em **Baixar o aplicativo**. O Android vai perguntar se pode instalar um
aplicativo de fora da loja; toque em **Permitir** ou em **Configuracoes** e
ligue a permissao. Depois abra o arquivo baixado e toque em **Instalar**.

Precisa de Android 8 ou mais novo.

> O aviso do Android e normal. Ele aparece porque o Voz nao e distribuido pela
> Play Store, e nao porque tenha algo errado com o arquivo.

## 2. Criar a conta

**Voce precisa de um codigo de convite.** Sem codigo nao da para criar conta:
quem cuida da administracao gera um codigo para cada pessoa e manda para voce.

O codigo tem a forma `ABCD-EFGH`. Pode digitar com letra minuscula e pode
esquecer o hifen que funciona do mesmo jeito.

1. Abra o Voz e escolha **Tenho convite**
2. Digite o codigo, escolha um nome de usuario e uma senha
3. Confirme

Cada codigo serve **uma vez so**. Depois de criada a conta, o aplicativo volta
para a tela de entrada e voce entra com o usuario e a senha que escolheu.

## 3. Achar e adicionar pessoas

Na aba **Contatos**, busque a pessoa pelo nome de usuario e mande um **pedido
de contato** — funciona como pedido de amizade.

- A pessoa recebe o pedido e voces so viram contato quando ela **aceita**
- Em **Pedidos recebidos** voce aceita ou recusa os que chegaram
- Em **Pedidos enviados** voce cancela um que mandou por engano
- O numero no icone de Contatos mostra quantos pedidos esperam resposta
- Se voces dois mandarem pedido um para o outro, viram contato na hora

A bolinha no canto da foto diz quem esta disponivel: **verde** para online,
**cinza** para offline. Quem esta online aparece no topo da lista.

## 4. Ligar para uma pessoa

Na aba **Contatos**, toque no botao de ligar ao lado do nome.

So da para ligar para quem ja e seu contato. Se a pessoa ainda nao aceitou o
pedido, o botao nao liga.

## 5. Ligar para varias pessoas ao mesmo tempo

Na lista de contatos, toque na **foto** das pessoas para marcar varias e depois
ligue. Todas tocam ao mesmo tempo e quem atender entra na mesma conversa.

## 6. Grupos (salas de voz)

A aba **Grupos** e diferente da chamada em grupo: sao **salas abertas**, que
ficam ali esperando.

- Qualquer pessoa cria um grupo, com um nome de ate 40 caracteres
- Todo mundo enxerga todos os grupos, com as fotos de quem esta la dentro
- **Entrar** leva direto para a sala: **nao toca no celular de ninguem**
- Da para sair e voltar quando quiser
- Cabem ate 50 pessoas na mesma sala
- Quem criou o grupo (e a administracao) pode apagar. Apagar com gente dentro
  encerra a conversa para todos, com o aviso "O grupo foi apagado"

Use a chamada normal quando quiser **chamar** alguem; use o grupo quando quiser
um lugar onde as pessoas **entram quando querem**.

## 7. Durante a chamada

Tres botoes, com legenda embaixo:

| Botao | O que faz |
| --- | --- |
| **Microfone / Mudo** | desliga o seu microfone. Voce continua ouvindo |
| **Viva voz** | joga o som no alto-falante |
| **Desligar** | encerra a sua participacao |

Na chamada em grupo aparece a foto de todo mundo. Quem esta falando ganha um
**anel verde**. Quem esta no mudo ganha um **selo vermelho** com o microfone
cortado. Quem ainda esta sendo chamado aparece apagado, ate atender.

Na chamada individual, se a outra pessoa se calar, aparece o aviso de que ela
esta com o microfone desligado — util para nao ficar falando sozinho.

## 8. Seu perfil

Na aba **Perfil**:

- **Foto**: escolha da galeria. Toque na camera no canto da foto para colocar,
  ou no X para tirar. A foto aparece para os seus contatos e nas chamadas
- **Trocar minha senha**
- **Bloqueados**: lista de quem voce bloqueou, com o botao de desbloquear
- **Sair**: pede confirmacao antes

## 9. Remover ou bloquear alguem

No menu de tres pontinhos ao lado do contato:

- **Remover contato** — voces saem da lista um do outro. Para voltar atras,
  alguem precisa mandar um pedido de novo
- **Bloquear** — tira da lista dos dois, apaga pedidos pendentes, e a pessoa
  nao consegue mais mandar pedido nem ligar para voce

**A pessoa bloqueada nao e avisada.** Para ela, o pedido simplesmente nao passa.

## 10. Esqueci minha senha

O cadastro nao pede e-mail, entao nao existe link de recuperacao por e-mail.
Toque em **esqueceu a senha** na tela de entrada: o pedido vai direto para a
administracao, que gera uma senha provisoria e te passa.

Ao entrar com a senha provisoria, o aplicativo obriga voce a escolher uma senha
nova antes de usar qualquer coisa.

---

# Parte 2 — Para a administracao

O painel fica em:

```
https://cuteanne.tech/admin
```

Entre com o usuario e a senha da administracao. O painel funciona no
computador e no celular.

## Resumo

Numeros do dia: quantas pessoas cadastradas, quantas online agora, quantos
convites disponiveis e quantos ja foram usados.

## Convites

E daqui que sai o acesso de cada pessoa.

1. Escreva os nomes na caixa, **um por linha**
2. Toque em **Gerar convites**
3. Um codigo sai para cada nome. Use **Copiar** e mande para a pessoa

Regras que o proprio servidor garante:

- **Um codigo por pessoa**, e cada codigo serve uma vez so
- Nome repetido na mesma lista vira um convite so
- Nome que **ja tem um convite disponivel** nao ganha um segundo. Para reemitir,
  cancele o antigo primeiro
- **Cancelar** um convite que ainda nao foi usado bloqueia o cadastro. Depois de
  usado, cancelar nao adianta — a acao passa a ser desativar a pessoa

## Pessoas

A lista de quem entrou, com qual convite, quantos aparelhos e se esta online.

| Botao | Quando usar |
| --- | --- |
| **Nova senha** | quando a pessoa esquece a senha. Gera uma provisoria e **mostra uma vez so** — copie antes de fechar |
| **Desativar** | corta o acesso na hora, inclusive de quem esta em chamada. A conta continua existindo e da para reativar |
| **Excluir** | apaga a conta de vez. Nao tem como desfazer |

Quem pediu recuperacao de senha aparece com a marca **esqueceu a senha**, entao
voce nao precisa ficar procurando.

**Desativar e o normal.** Prefira desativar quando a pessoa so nao deve mais
entrar: o historico fica de pe e da para voltar atras. Excluir e para conta de
teste ou engano.

## Grupos

Todos os grupos criados, com quem esta dentro de cada sala. A administracao pode
apagar qualquer grupo; apagar com gente dentro encerra a conversa para todos.

## Chamadas

Historico do que aconteceu: quando, que tipo, quem participou, como terminou,
quanto durou e a qualidade medida.

A coluna de qualidade mostra perda, jitter e tempo de resposta. **Quando alguem
reclamar de voz picotada, e aqui que se olha** — numero alto de perda explica.
Chamada sem medicao aparece como "sem amostra", nao como erro.

Da para **Remover** uma chamada ou **Limpar historico** (apaga todas as
encerradas). Chamada em andamento nunca sai.

## Minha senha

No topo do painel, **Minha senha** troca a senha da propria administracao.

---

# Problemas comuns

**"Nao consigo instalar, o celular bloqueia."**
E a permissao de instalar fora da loja. Abra Configuracoes e libere para o
navegador ou para o gerenciador de arquivos, depois abra o arquivo de novo.

**"O codigo de convite nao funciona."**
Confira se ja nao foi usado — cada um serve uma vez. Cancelado tambem nao
entra. Maiuscula, minuscula e hifen nao importam.

**"Nao aparece ninguem nos meus contatos."**
Contato so existe depois que a outra pessoa **aceita** o pedido. Veja em
Pedidos enviados se ainda esta esperando.

**"Nao consigo ligar para uma pessoa."**
Ou voces ainda nao sao contatos, ou ela desativou/bloqueou. Nao da para saber
qual — e de proposito.

**"A chamada nao chega quando o app esta fechado."**
O aviso chega por notificacao. Se nao chega, quase sempre e a economia de
bateria do fabricante matando o aplicativo em segundo plano. Nas configuracoes
do celular, marque o Voz como **sem restricao de bateria**. Xiaomi, Oppo e
Samsung sao os mais agressivos nisso.

**"A voz fica picotada."**
Olhe a qualidade daquela chamada no painel. Perda alta quer dizer internet
ruim de um dos lados.

**"Esqueci a senha da administracao."**
Use **esqueceu a senha** na tela de entrada do aplicativo com o usuario da
administracao, ou peca a quem cuida do servidor para rodar.
