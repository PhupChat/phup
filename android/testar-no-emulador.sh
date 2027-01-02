#!/bin/bash
# Instala o app de teste no Android aberto neste computador, roda os testes e guarda as telas em android/telas.
set -eo pipefail
cd "$(dirname "$0")"
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# O EarTest precisa que o aparelho vá à orelha e saia dela. Só um áudio tocando liga o sensor: os outros testes nem percebem.
while true; do
  adb emu sensor set proximity 0 > /dev/null || true
  sleep 4
  adb emu sensor set proximity 10 > /dev/null || true
  sleep 4
done &
orelha=$!
trap 'kill $orelha; adb emu sensor set proximity 10 > /dev/null || true' EXIT
adb shell am instrument -w br.com.kobbo.phup.test/androidx.test.runner.AndroidJUnitRunner | tee emulador.log
mkdir -p telas && adb pull /sdcard/Android/data/br.com.kobbo.phup/files/ligar.png telas/ || true
mkdir -p telas
for tela in video deslizar-lida deslizar-nao-lida marcada-nao-lida deslizar-acoes deslizar-apagar nuvem-aparencia nuvem-conversas nuvem-deslizar nuvem-busca nuvem-chamadas nuvem-momentos nuvem-voce nuvem-conversa grupo-fotos lugares lugares-conversa lugares-explicacao lugares-novo lugares-mapa lugares-mapa-perto dados-da-mensagem privacidade; do
  adb pull "/sdcard/Android/data/br.com.kobbo.phup/files/$tela.png" telas/ || true
done
# O comando acima termina bem mesmo quando um teste falha.
grep -q '^OK (' emulador.log
for tela in sobre codigos-abertos licenca; do
  adb pull "/sdcard/Android/data/br.com.kobbo.phup/files/$tela.png" telas/ || true
done
