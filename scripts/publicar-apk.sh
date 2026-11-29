#!/usr/bin/env bash
# Publica o APK de release em https://cuteanne.tech/baixar.
#
# O arquivo vai para o servidor com a versao no nome (voz-0.4.1.apk), e
# voz.apk passa a apontar para ele, para quem ainda tem o link antigo.
# versao.json alimenta a pagina de download. Ficam as 3 ultimas versoes.
#
# Uso, da raiz do repositorio, depois de "gradle assembleRelease":
#   scripts/publicar-apk.sh
set -euo pipefail

HOST="${VOZ_HOST:-root@2.25.242.123}"
DIR=/var/www/voz
KEEP=3

cd "$(dirname "$0")/.."
VERSION=$(sed -n 's/^voz.versionName=//p' android/gradle.properties | tr -d '\r')
CODE=$(sed -n 's/^voz.versionCode=//p' android/gradle.properties | tr -d '\r')
FILE="voz-$VERSION.apk"
APK="android/app/build/outputs/apk/release/$FILE"

[ -f "$APK" ] || { echo "Nao achei $APK. Rode 'gradle assembleRelease' em android/ antes."; exit 1; }

SIZE=$(wc -c < "$APK" | tr -d ' ')
SHA=$(sha256sum "$APK" | cut -c1-64)
NOW=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo "Publicando $FILE (versionCode $CODE, $SIZE bytes)"

scp -q "$APK" "$HOST:$DIR/$FILE.tmp"
ssh "$HOST" "set -e
  cd $DIR
  mv $FILE.tmp $FILE
  # O link antigo continua valendo e sempre entrega a versao mais nova.
  ln -sfn $FILE voz.apk
  printf '{\"version\":\"%s\",\"versionCode\":%s,\"file\":\"%s\",\"size\":%s,\"sha256\":\"%s\",\"publishedAt\":\"%s\"}\n' \
    '$VERSION' '$CODE' '$FILE' '$SIZE' '$SHA' '$NOW' > versao.json
  # Guarda so as $KEEP mais novas, para ter como voltar atras rapido.
  ls -1t voz-*.apk | tail -n +$((KEEP + 1)) | xargs -r rm -f
  chown -h caddy:caddy $FILE voz.apk versao.json
  chmod 644 $FILE versao.json
  ls -la $DIR"

REMOTE=$(curl -fsSL "https://cuteanne.tech/baixar/$FILE" | sha256sum | cut -c1-64)
[ "$REMOTE" = "$SHA" ] && echo "OK: https://cuteanne.tech/baixar/$FILE confere com o arquivo local." \
  || { echo "ERRO: o arquivo baixado nao confere com o local."; exit 1; }
