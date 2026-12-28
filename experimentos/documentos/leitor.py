"""Lê a data de nascimento de RG, CIN e CNH, no próprio computador.

Na dúvida, recusa: uma data errada é pior do que pedir outra foto. Não confere se o documento
é verdadeiro.
"""

import re
import unicodedata
from dataclasses import dataclass, field
from datetime import date
from difflib import SequenceMatcher

import cv2
import numpy as np
from rapidocr import RapidOCR

LADO = 1800
MESES = "JAN FEV MAR ABR MAI JUN JUL AGO SET OUT NOV DEZ".split()
# Palavras impressas nos modelos, para reconhecer o documento e o lado certo da foto.
PALAVRAS = [
    "NASCIMENTO", "FILIACAO", "NATURALIDADE", "EXPEDICAO", "REGISTRO GERAL", "HABILITACAO",
    "VALIDADE", "EMISSAO", "IDENTIDADE", "REPUBLICA FEDERATIVA", "TERRITORIO NACIONAL",
    "NACIONALIDADE", "CPF", "NOME",
]
DATA = re.compile(
    r"(?<!\d)(\d{2})\s?[/.\-]\s?(\d{2}|" + "|".join(MESES) + r")\s?[/.\-]\s?((?:19|20)\d{2})(?!\d)"
)
MRZ = re.compile(r"(\d{6})(\d)[MFX<](\d{6})(\d)BRA")


@dataclass
class Leitura:
    nascimento: date | None = None
    motivo: str = ""
    fonte: str = ""
    textos: list[str] = field(default_factory=list)


@dataclass
class Linha:
    texto: str
    x: float
    y: float
    largura: float
    altura: float
    nota: float


def simples(texto: str) -> str:
    texto = unicodedata.normalize("NFD", texto.upper())
    return "".join(c for c in texto if not unicodedata.combining(c))


def datas_em(texto: str) -> list[date]:
    achadas = []
    for dia, mes, ano in DATA.findall(simples(texto)):
        mes = MESES.index(mes) + 1 if mes in MESES else int(mes)
        try:
            achadas.append(date(int(ano), mes, int(dia)))
        except ValueError:
            pass
    return achadas


def digito(texto: str) -> int:
    return sum(int(c) * (7, 3, 1)[i % 3] for i, c in enumerate(texto)) % 10


def nascimento_mrz(textos: list[str], hoje: date) -> date | None:
    """A linha 2 do código no estilo passaporte, só se os dígitos verificadores baterem."""
    for texto in textos:
        achado = MRZ.search(simples(texto).replace(" ", ""))
        if not achado:
            continue
        nascimento, d1, validade, d2 = achado.groups()
        if digito(nascimento) != int(d1) or digito(validade) != int(d2):
            continue
        ano, mes, dia = (int(nascimento[i : i + 2]) for i in (0, 2, 4))
        ano += 2000 if 2000 + ano <= hoje.year else 1900
        try:
            return date(ano, mes, dia)
        except ValueError:
            pass
    return None


def parecido(texto: str, palavra: str) -> bool:
    if palavra in texto:
        return True
    n = len(palavra)
    if n < 8:
        return False
    return any(
        SequenceMatcher(None, texto[i : i + n], palavra).ratio() >= 0.8
        for i in range(max(1, len(texto) - n + 1))
    )


class Leitor:
    def __init__(self):
        self.ocr = RapidOCR(params={"Global.log_level": "error"})

    def _linhas(self, imagem) -> list[Linha]:
        r = self.ocr(imagem, use_det=True, use_cls=False, use_rec=True)
        if r.boxes is None:
            return []
        linhas = []
        for caixa, texto, nota in zip(r.boxes, r.txts, r.scores):
            (x0, y0), (x1, y1) = caixa.min(0), caixa.max(0)
            linhas.append(Linha(simples(texto), x0, y0, x1 - x0, y1 - y0, float(nota)))
        return linhas

    def _endireitar(self, imagem):
        """Escolhe entre os quatro lados o que mostra mais palavras dos modelos."""

        def pontos(linhas):
            return sum(any(parecido(l.texto, p) for l in linhas) for p in PALAVRAS)

        linhas = self._linhas(imagem)
        melhor, total = (imagem, linhas), pontos(linhas)
        # O modelo lê até texto deitado, mas aí a posição dos campos não vale.
        deitada = sum(l.altura > l.largura for l in linhas) > len(linhas) / 2
        if deitada:
            giros, total = (cv2.ROTATE_90_CLOCKWISE, cv2.ROTATE_90_COUNTERCLOCKWISE), -1
        else:
            giros = (cv2.ROTATE_180,) if total < 4 else ()
        for giro in giros:
            outra = cv2.rotate(imagem, giro)
            linhas = self._linhas(outra)
            if (novo := pontos(linhas)) > total:
                melhor, total = (outra, linhas), novo
            if total >= 4:
                break
        return *melhor, total

    def _ao_lado_do_rotulo(self, linhas: list[Linha]) -> Linha | None:
        """A data mais perto de NASCIMENTO: na mesma linha, logo abaixo ou ao lado."""
        com_data = [l for l in linhas if datas_em(l.texto)]
        melhor, menor = None, float("inf")
        for rotulo in linhas:
            if not parecido(rotulo.texto, "NASCIMENTO"):
                continue
            if datas_em(rotulo.texto):
                return rotulo
            for l in com_data:
                a = max(l.altura, rotulo.altura)
                abaixo = l.y + l.altura / 2 - rotulo.y - rotulo.altura / 2
                sobra = max(rotulo.x - (l.x + l.largura), l.x - (rotulo.x + rotulo.largura), 0)
                if -1.2 * a <= abaixo <= 3.5 * a and sobra <= 6 * a:
                    distancia = abs(abaixo) + sobra
                    if distancia < menor:
                        melhor, menor = l, distancia
        return melhor

    def _confirma(self, imagem, linha: Linha, data: date) -> bool:
        """Lê de novo só o trecho da data, de dois jeitos, para pegar um número trocado."""
        m = linha.altura * 0.35
        y0, x0 = max(0, int(linha.y - m)), max(0, int(linha.x - m))
        trecho = imagem[y0 : int(linha.y + linha.altura + m), x0 : int(linha.x + linha.largura + m)]
        trecho = cv2.resize(trecho, None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC)
        cinza = cv2.createCLAHE(2.0, (4, 4)).apply(cv2.cvtColor(trecho, cv2.COLOR_BGR2GRAY))
        lidas = []
        for versao in (trecho, cv2.cvtColor(cinza, cv2.COLOR_GRAY2BGR)):
            r = self.ocr(versao, use_det=False, use_cls=False, use_rec=True)
            lidas += [min(d) for t in (r.txts or []) if (d := datas_em(t))]
        return bool(lidas) and set(lidas) == {data}

    def ler(self, frente: bytes, verso: bytes | None = None, hoje: date | None = None) -> Leitura:
        hoje = hoje or date.today()
        visuais, mrzs, todas, textos, palavras = [], [], [], [], 0
        duvida = False
        for foto in filter(None, (frente, verso)):
            # O OpenCV já aplica o giro gravado pela câmera.
            imagem = cv2.imdecode(np.frombuffer(foto, np.uint8), cv2.IMREAD_COLOR)
            if imagem is None:
                return Leitura(motivo="foto inválida")
            escala = LADO / max(imagem.shape[:2])
            if escala < 1:
                imagem = cv2.resize(imagem, None, fx=escala, fy=escala, interpolation=cv2.INTER_AREA)
            imagem, linhas, pontos = self._endireitar(imagem)
            palavras += pontos
            textos += [l.texto for l in linhas]
            todas += [d for l in linhas for d in datas_em(l.texto)]
            if mrz := nascimento_mrz([l.texto for l in linhas], hoje):
                mrzs.append(mrz)
            if linha := self._ao_lado_do_rotulo(linhas):
                data = min(datas_em(linha.texto))
                visuais.append(data)
                duvida |= linha.nota < 0.85 or not self._confirma(imagem, linha, data)

        def recusa(motivo):
            return Leitura(motivo=motivo, textos=textos)

        if palavras < 3:
            return recusa("documento não reconhecido")
        if len(set(visuais + mrzs)) > 1:
            return recusa("datas de nascimento diferentes")
        if not visuais and not mrzs:
            return recusa("data de nascimento não encontrada")
        nascimento = (mrzs + visuais)[0]
        if not mrzs and duvida:
            return recusa("data pouco legível")
        # Emissão, validade e primeira habilitação vêm sempre depois do nascimento.
        if any(d < nascimento for d in todas):
            return recusa("há uma data anterior ao nascimento")
        if not 0 <= hoje.year - nascimento.year <= 120 or nascimento > hoje:
            return recusa("data de nascimento impossível")
        fonte = "código e texto" if mrzs and visuais else "código" if mrzs else "texto"
        return Leitura(nascimento, fonte=fonte, textos=textos)


if __name__ == "__main__":
    import sys

    r = Leitor().ler(*(open(caminho, "rb").read() for caminho in sys.argv[1:3]))
    print(f"nascimento: {r.nascimento} (pelo {r.fonte})" if r.nascimento else f"recusado: {r.motivo}")
