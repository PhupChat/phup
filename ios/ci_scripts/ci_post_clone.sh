#!/bin/sh
# O Xcode Cloud roda isto depois de baixar o código. O nome e a pasta são os que ele exige.
# Instala o que falta para compilar: Rust, Java e as configurações do Gradle.
set -eu
cd "$(dirname "$0")/../.."

export HOMEBREW_NO_AUTO_UPDATE=1 HOMEBREW_NO_INSTALL_CLEANUP=1
brew install openjdk@17 rustup

# A etapa do Kotlin, no project.yml, procura o Java aqui.
ln -sfn "$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home" "$HOME/.phup-java"

mkdir -p "$HOME/.gradle"
{
  # A versão final do código em Kotlin pede mais memória.
  echo 'org.gradle.jvmargs=-Xmx5g -Dfile.encoding=UTF-8'
  # O Xcode Cloud sai para a internet por um proxy, e o Java não lê estas variáveis sozinho.
  proxy="${HTTPS_PROXY:-${HTTP_PROXY:-}}"
  if [ -n "$proxy" ]; then
    address="${proxy#*://}"
    address="${address%%/*}"
    address="${address##*@}"
    for kind in http https; do
      echo "systemProp.$kind.proxyHost=${address%%:*}"
      echo "systemProp.$kind.proxyPort=${address##*:}"
    done
  fi
} >> "$HOME/.gradle/gradle.properties"

PATH="$(brew --prefix rustup)/bin:$PATH"
export PATH
rustup default stable
ios/crypto.sh
