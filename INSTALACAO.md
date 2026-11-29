# Voz — acessos e instalacao em servidor novo

## 1. Servidor (VPS)

| Item | Valor |
| --- | --- |
| Provedor | Hostinger (VPS) |
| IP | `2.25.242.123` |
| Sistema | Ubuntu 26.04 LTS, 1 vCPU, 4 GB de RAM, 48 GB de disco |
| Acesso | `ssh root@2.25.242.123`, so por chave SSH |
| Chave SSH | `~/.ssh/id_ed25519` na maquina de quem desenvolveu |
| Senha de root | Anne!234567890 |
| Painel | hpanel.hostinger.com, com a conta Hostinger que contratou a VPS |

## 2. Dominio

| Item | Valor |
| --- | --- |
| Dominio | `cuteanne.tech` |
| Registrado em | Hostinger, na mesma conta da VPS |
| DNS | Registro `A` de `cuteanne.tech` apontando para `2.25.242.123` |


## 3. Instalar em servidor novo

Vale para Ubuntu 24.04 ou mais novo, como root. Troque `NOVO_IP` pelo IP do
servidor novo. Mantendo o dominio `cuteanne.tech`, o aplicativo ja instalado
continua funcionando.

### 3.1 DNS

No painel do dominio, aponte o registro `A` de `cuteanne.tech` para `NOVO_IP`.
O Caddy so consegue o certificado depois que o DNS propagar.

### 3.2 Pacotes

```bash
apt update && apt upgrade -y
apt install -y git curl ufw coturn

# Node 24 (o servidor exige 22.5 ou mais novo)
curl -fsSL https://deb.nodesource.com/setup_24.x | bash -
apt install -y nodejs

# Caddy
apt install -y debian-keyring debian-archive-keyring apt-transport-https
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' > /etc/apt/sources.list.d/caddy-stable.list
apt update && apt install -y caddy
```

### 3.3 Firewall

```bash
ufw allow 22/tcp
ufw allow 80/tcp
ufw allow 443/tcp
ufw allow 3478/tcp
ufw allow 3478/udp
ufw allow 49152:50175/udp
ufw allow 7881/tcp
ufw allow 7882/udp
ufw enable
```

As portas 8080 (Node) e 7880 (LiveKit) ficam fechadas: so o Caddy chega nelas.

### 3.4 Banco de dados

Para levar contas, contatos e grupos, pare o servico no servidor antigo e copie
os tres arquivos:

```bash
# no servidor antigo
systemctl stop voz
scp /var/lib/voz/voz.db* root@NOVO_IP:/var/lib/voz/

# no servidor novo
chown voz:voz /var/lib/voz/voz.db*
```

Comecando do zero, pule este passo: o banco e criado na primeira subida.

### 3.5 Subir tudo

```bash
systemctl daemon-reload
systemctl enable --now voz livekit coturn
systemctl restart caddy
```

### 3.6 Conta de administracao

So em instalacao do zero. Com o banco copiado, a conta antiga ja existe.

```bash
cd /opt/voz/server
sudo -u voz env HOME=/opt/voz node scripts/bootstrap-admin.js <usuario> <senha> "<nome>"
```
