#!/usr/bin/env python3
"""Gera a lista de códigos abertos que o app mostra em Você > Sobre o Phup.

python3 android/licencas/gerar.py             refaz a lista; precisa de internet e do Rust
python3 android/licencas/gerar.py --conferir  só diz se ela ficou para trás

As versões vêm dos arquivos do projeto. Uma biblioteca nova no Gradle ou no Xcode entra em PROJETOS;
as da criptografia (Rust) entram sozinhas.
"""

import json
import re
import subprocess
import sys
import tomllib
import urllib.request
from pathlib import Path

ANDROID = Path(__file__).resolve().parent.parent
CRYPTO = ANDROID.parent / "crypto"
LISTA = ANDROID / "app/src/commonMain/composeResources/files/licencas.json"
GITHUB = "https://raw.githubusercontent.com/"
APACHE = "https://www.apache.org/licenses/LICENSE-2.0.txt"
MPL = "https://raw.githubusercontent.com/mozilla/uniffi-rs/main/LICENSE"

# Nome, versão, licença, texto da licença, site e em quais celulares está.
# A versão é a chave em gradle/libs.versions.toml, "=" e o número, ou nada. {v} no texto é a versão.
TODOS, SO_ANDROID, SO_IPHONE = "todos", "android", "iphone"
PROJETOS = [
    ("Kotlin", "kotlin", "Apache 2.0", APACHE, "https://github.com/JetBrains/kotlin", TODOS),
    ("Compose Multiplatform", "composeMultiplatform", "Apache 2.0", APACHE, "https://github.com/JetBrains/compose-multiplatform", TODOS),
    ("kotlinx.coroutines", "coroutines", "Apache 2.0", APACHE, "https://github.com/Kotlin/kotlinx.coroutines", TODOS),
    ("kotlinx.serialization", "serialization", "Apache 2.0", APACHE, "https://github.com/Kotlin/kotlinx.serialization", TODOS),
    ("kotlinx-datetime", "datetime", "Apache 2.0", APACHE, "https://github.com/Kotlin/kotlinx-datetime", TODOS),
    ("kotlinx-io", "kotlinxIo", "Apache 2.0", APACHE, "https://github.com/Kotlin/kotlinx-io", TODOS),
    ("QRCode Kotlin", "qrcode", "MIT", GITHUB + "g0dkar/qrcode-kotlin/main/LICENSE", "https://github.com/g0dkar/qrcode-kotlin", TODOS),
    ("Emojibase", None, "MIT", "LICENSE-emojibase.txt", "https://github.com/milesj/emojibase", TODOS),
    ("Figtree", None, "OFL 1.1", "LICENSE-figtree.txt", "https://github.com/erikdkennedy/figtree", TODOS),
    ("Gabarito", None, "OFL 1.1", "LICENSE-gabarito.txt", "https://github.com/naipefoundry/gabarito", TODOS),
    ("Jetpack Compose", "composeBom", "Apache 2.0", APACHE, "https://github.com/androidx/androidx", SO_ANDROID),
    ("AndroidX Core", "core", "Apache 2.0", APACHE, "https://github.com/androidx/androidx", SO_ANDROID),
    ("AndroidX Activity", "activity", "Apache 2.0", APACHE, "https://github.com/androidx/androidx", SO_ANDROID),
    ("AndroidX Lifecycle", "lifecycle", "Apache 2.0", APACHE, "https://github.com/androidx/androidx", SO_ANDROID),
    ("AndroidX Navigation", "navigation", "Apache 2.0", APACHE, "https://github.com/androidx/androidx", SO_ANDROID),
    ("AndroidX CameraX", "camera", "Apache 2.0", APACHE, "https://github.com/androidx/androidx", SO_ANDROID),
    ("AndroidX Media3", "media3", "Apache 2.0", APACHE, "https://github.com/androidx/media", SO_ANDROID),
    ("OkHttp", "okhttp", "Apache 2.0", APACHE, "https://github.com/square/okhttp", SO_ANDROID),
    ("Okio", None, "Apache 2.0", APACHE, "https://github.com/square/okio", SO_ANDROID),
    ("Firebase Messaging", "firebaseMessaging", "Apache 2.0", APACHE, "https://github.com/firebase/firebase-android-sdk", SO_ANDROID),
    ("ZXing", "zxing", "Apache 2.0", APACHE, "https://github.com/zxing/zxing", SO_ANDROID),
    ("JNA", "jna", "Apache 2.0", APACHE, "https://github.com/java-native-access/jna", SO_ANDROID),
    ("libffi", None, "MIT", GITHUB + "java-native-access/jna/5.17.0/native/libffi/LICENSE", "https://github.com/libffi/libffi", SO_ANDROID),
    ("MapLibre Native", "maplibre", "BSD de 2 cláusulas e outras", GITHUB + "maplibre/maplibre-native/android-v{v}/platform/android/LICENSE.md", "https://github.com/maplibre/maplibre-native", SO_ANDROID),
    ("MapLibre Java", None, "MIT", GITHUB + "maplibre/maplibre-java/main/LICENSE", "https://github.com/maplibre/maplibre-java", SO_ANDROID),
    ("MapLibre Gestures", None, "BSD de 2 cláusulas", GITHUB + "maplibre/maplibre-gestures-android/main/LICENSE.md", "https://github.com/maplibre/maplibre-gestures-android", SO_ANDROID),
    ("Gson", None, "Apache 2.0", APACHE, "https://github.com/google/gson", SO_ANDROID),
    ("Timber", None, "Apache 2.0", APACHE, "https://github.com/JakeWharton/timber", SO_ANDROID),
    ("Skia", None, "BSD de 3 cláusulas", GITHUB + "google/skia/main/LICENSE", "https://github.com/google/skia", SO_IPHONE),
    ("Skiko", None, "Apache 2.0", APACHE, "https://github.com/JetBrains/skiko", SO_IPHONE),
    ("HarfBuzz", None, "MIT", GITHUB + "harfbuzz/harfbuzz/main/COPYING", "https://github.com/harfbuzz/harfbuzz", SO_IPHONE),
    ("ICU", None, "Unicode 3.0 e outras", GITHUB + "unicode-org/icu/main/LICENSE", "https://github.com/unicode-org/icu", SO_IPHONE),
    ("WebRTC", "webrtc", "BSD de 3 cláusulas", GITHUB + "webrtc-sdk/webrtc/main/LICENSE", "https://webrtc.org", SO_ANDROID),
    ("WebRTC", "ios", "BSD de 3 cláusulas", GITHUB + "webrtc-sdk/webrtc/main/LICENSE", "https://webrtc.org", SO_IPHONE),
    ("Opus", None, "BSD de 3 cláusulas", GITHUB + "xiph/opus/main/COPYING", "https://github.com/xiph/opus", TODOS),
    ("libvpx", None, "BSD de 3 cláusulas", GITHUB + "webmproject/libvpx/main/LICENSE", "https://github.com/webmproject/libvpx", TODOS),
    ("libaom", None, "BSD de 2 cláusulas", GITHUB + "mozilla/aom/master/LICENSE", "https://aomedia.googlesource.com/aom", TODOS),
    ("dav1d", None, "BSD de 2 cláusulas", GITHUB + "videolan/dav1d/master/COPYING", "https://github.com/videolan/dav1d", TODOS),
    ("libyuv", None, "BSD de 3 cláusulas", GITHUB + "lemenkov/libyuv/master/LICENSE", "https://chromium.googlesource.com/libyuv/libyuv", TODOS),
    ("libsrtp", None, "BSD de 3 cláusulas", GITHUB + "cisco/libsrtp/main/LICENSE", "https://github.com/cisco/libsrtp", TODOS),
    ("BoringSSL", None, "Apache 2.0 e outras", GITHUB + "google/boringssl/main/LICENSE", "https://github.com/google/boringssl", TODOS),
    ("Abseil", None, "Apache 2.0", APACHE, "https://github.com/abseil/abseil-cpp", TODOS),
    ("Rust", None, "Apache 2.0", APACHE, "https://github.com/rust-lang/rust", TODOS),
]

NOMES_DAS_LICENCAS = {"BSD-3-Clause": "BSD de 3 cláusulas", "MPL-2.0": "MPL 2.0"}


def versoes():
    v = tomllib.loads((ANDROID / "gradle/libs.versions.toml").read_text())["versions"]
    v["ios"] = re.search(r"exactVersion: (\S+)", (ANDROID.parent / "ios/project.yml").read_text())[1]
    return v


def cargo(*args):
    return subprocess.run(["cargo", *args], cwd=CRYPTO, check=True, stdout=subprocess.PIPE, text=True).stdout


def caixas():
    """O que da criptografia vai de fato no app: {(nome, versão): onde}."""
    alvos = {}
    for onde, alvo in ((SO_ANDROID, "aarch64-linux-android"), (SO_IPHONE, "aarch64-apple-ios")):
        arvore = cargo("tree", "--locked", "--target", alvo, "-e", "normal,no-proc-macro", "--prefix", "none", "-f", "{p}")
        for linha in arvore.splitlines():
            nome, versao = linha.split()[:2]
            if nome != "phup-crypto":
                alvos.setdefault((nome, versao.removeprefix("v")), set()).add(onde)
    return {caixa: TODOS if len(onde) == 2 else onde.pop() for caixa, onde in sorted(alvos.items())}


def base():
    v = versoes()
    projetos = []
    for nome, chave, licenca, texto, site, onde in PROJETOS:
        versao = v[chave] if chave else ""
        projetos.append({"nome": nome, "versao": versao, "licenca": licenca, "texto": texto.format(v=versao), "site": site, "onde": onde})
    return projetos


def baixar(endereco):
    if not endereco.startswith("https://"):
        return (ANDROID / endereco).read_text()
    with urllib.request.urlopen(endereco, timeout=60) as resposta:
        return resposta.read().decode()


def arrumar(texto):
    """Desfaz as quebras a cada 80 letras, que numa tela estreita cortariam as frases no meio."""
    if texto.startswith("/*"):
        texto = re.sub(r"^ ?(/\*|\*/|\*)", "", texto, flags=re.M)
    texto = re.sub(r"^#+ *\[(.+?)\]\((.+?)\)", r"\1 (\2)", texto.replace("\r", ""), flags=re.M)
    # Enfeites: o "#" que comenta cada linha e as linhas de traços.
    texto = re.sub(r"^#+ ?", "", texto, flags=re.M)
    texto = re.sub(r"^[ \t]*([-=*#/])\1{3,}[ \t]*$", "", texto, flags=re.M)
    paragrafos = []
    for bloco in re.split(r"\n\s*\n", re.sub(r"^```.*$", "", texto, flags=re.M)):
        linhas = []
        for linha in filter(None, map(str.strip, bloco.split("\n"))):
            nova = re.match(r"(copyright|\(c\)|©|[-*•] |\d+[.)] |\([a-z0-9]+\) |https?:)", linha, re.I)
            if linhas and not nova:
                linhas[-1] += " " + linha
            else:
                linhas.append(linha)
        if linhas:
            paragrafos.append("\n".join(linhas))
    return "\n\n".join(paragrafos)


def gerar():
    projetos = base()
    textos = {}

    def guardar(texto):
        texto = arrumar(texto)
        return textos.setdefault(texto, len(textos))

    baixados = {}
    for projeto in projetos:
        endereco = projeto["texto"]
        if endereco not in baixados:
            baixados[endereco] = guardar(baixar(endereco))
        projeto["texto"] = baixados[endereco]

    dados = {(p["name"], p["version"]): p for p in json.loads(cargo("metadata", "--locked", "--format-version", "1"))["packages"]}
    for (nome, versao), onde in caixas().items():
        pacote = dados[nome, versao]
        licenca = pacote["license"].replace("/", " OR ")
        opcoes = licenca.split(" OR ")
        if "Apache-2.0" in opcoes:
            # Quem deixa escolher fica com a Apache, que tem um texto só para todos.
            licenca, texto = "Apache 2.0", baixados[APACHE]
            avisos = sorted(Path(pacote["manifest_path"]).parent.glob("NOTICE*"))
            if avisos:
                texto = guardar(baixar(APACHE) + "\n\n" + avisos[0].read_text())
        else:
            licenca = next(o for o in opcoes if o in ("MIT", "BSD-3-Clause", "MPL-2.0"))
            pasta = Path(pacote["manifest_path"]).parent
            arquivos = sorted(p for p in pasta.iterdir() if re.match(r"(licen[sc]e|copying)", p.name, re.I) and p.is_file())
            arquivo = next((p for p in arquivos if licenca.split("-")[0].lower() in p.name.lower()), arquivos[0] if arquivos else None)
            if arquivo:
                texto = guardar(arquivo.read_text())
            elif licenca == "MPL-2.0":
                texto = guardar(baixar(MPL))
            else:
                texto = guardar(sem_arquivo(pacote))
            licenca = NOMES_DAS_LICENCAS.get(licenca, licenca)
        site = pacote["repository"] or f"https://crates.io/crates/{nome}"
        projetos.append({"nome": nome, "versao": versao, "licenca": licenca, "texto": texto, "site": site, "onde": onde})

    projetos.sort(key=lambda p: (p["nome"].lower(), p["onde"]))
    LISTA.write_text(json.dumps({"projetos": projetos, "textos": list(textos)}, ensure_ascii=False, indent=1) + "\n")
    print(f"{len(projetos)} projetos e {len(textos)} textos em {LISTA.relative_to(ANDROID.parent)}")


# Pacotes publicados sem o arquivo da licença: ele está só no repositório de cada um.
REPOSITORIOS = {
    "https://github.com/openmls/openmls": GITHUB + "openmls/openmls/main/LICENSE",
}


def sem_arquivo(pacote):
    endereco = next((e for r, e in REPOSITORIOS.items() if (pacote["repository"] or "").startswith(r)), None)
    if not endereco:
        sys.exit(f"{pacote['name']} não traz a licença. Ponha o endereço dela em REPOSITORIOS.")
    return baixar(endereco)


def conferir():
    def chaves(projetos):
        return {(p["nome"], p["versao"], p["onde"]) for p in projetos}

    certos = chaves(base()) | {(nome, versao, onde) for (nome, versao), onde in caixas().items()}
    atuais = chaves(json.loads(LISTA.read_text())["projetos"])
    if certos != atuais:
        for projeto in sorted(certos ^ atuais):
            print("falta" if projeto in certos else "sobra", *projeto)
        sys.exit("A lista de códigos abertos ficou para trás. Rode python3 android/licencas/gerar.py e mande o resultado.")
    print(f"{len(atuais)} projetos, todos em dia.")


if __name__ == "__main__":
    conferir() if sys.argv[1:] == ["--conferir"] else gerar()
