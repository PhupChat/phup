"""Desenha modelos fictícios de documentos e os estraga como uma foto de celular.

São esquemas: imitam a posição e o texto dos campos, não o visual dos documentos, e trazem a
palavra FICTÍCIO impressa.
"""

import random
from datetime import date, timedelta

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

FONTES = "/usr/share/fonts/truetype/liberation/Liberation"
NOMES = "ANA BRUNO CARLA DIEGO ELISA FABIO GABRIELA HUGO IARA JOAO LARISSA MARCOS".split()
SOBRENOMES = "SILVA SOUZA COSTA PEREIRA ALMEIDA RIBEIRO GOMES MARTINS BARBOSA".split()
CIDADES = ["SAO PAULO, SP", "RECIFE, PE", "CURITIBA, PR", "BELEM, PA", "SALVADOR, BA"]
MESES = "JAN FEV MAR ABR MAI JUN JUL AGO SET OUT NOV DEZ".split()
TIPOS = ["rg_antigo", "cin", "cnh_antiga", "cnh_nova"]
FOTOS = ["boa", "media", "ruim"]
HOJE = date(2026, 12, 28)


def fonte(tamanho, nome="Sans-Regular"):
    return ImageFont.truetype(f"{FONTES}{nome}.ttf", tamanho)


def br(d):
    return d.strftime("%d/%m/%Y")


def digito(t):
    valor = lambda c: 0 if c == "<" else int(c) if c.isdigit() else ord(c) - 55
    return str(sum(valor(c) * (7, 3, 1)[i % 3] for i, c in enumerate(t)) % 10)


def pessoa(r, tipo):
    minimo = 18 if tipo.startswith("cnh") else 10
    # Metade perto das idades que importam: 13, 16 e 18.
    idade = r.uniform(minimo, 20) if r.random() < 0.5 else r.uniform(minimo, 75)
    nasc = HOJE - timedelta(days=int(idade * 365.25) + 5)
    emissao = HOJE - timedelta(days=r.randint(1, min(3000, int(idade * 365) - 60)))
    if tipo.startswith("cnh"):
        emissao = max(emissao, nasc + timedelta(days=18 * 366))
        emissao = min(emissao, HOJE)
    nome = lambda: " ".join([r.choice(NOMES), *r.sample(SOBRENOMES, 2)])
    return {
        "nome": nome(), "mae": nome(), "pai": nome(), "cidade": r.choice(CIDADES),
        "nasc": nasc, "emissao": emissao, "validade": emissao + timedelta(days=3650),
        "numero": "".join(r.choices("0123456789", k=9)),
        "cpf": "{}{}{}.{}{}{}.{}{}{}-{}{}".format(*r.choices("0123456789", k=11)),
    }


def documento(r, tipo, p):
    w, h = {"rg_antigo": (1020, 680), "cin": (1012, 638), "cnh_antiga": (1000, 720), "cnh_nova": (1000, 1240)}[tipo]
    fundo = {"rg_antigo": (222, 232, 214), "cin": (226, 236, 232), "cnh_antiga": (232, 232, 214), "cnh_nova": (230, 234, 224)}[tipo]
    im = Image.new("RGB", (w, h), fundo)
    d = ImageDraw.Draw(im)
    for k in range(0, h + 200, 9):
        onda = [(x, k - 60 + 22 * np.sin(x / 70 + k / 40)) for x in range(0, w + 20, 20)]
        d.line(onda, fill=tuple(c - 22 for c in fundo), width=1)
    d.text((w * 0.60, h * 0.9 if tipo != "cnh_nova" else 640), "FICTICIO", font=fonte(44, "Sans-Bold"), fill=(200, 130, 130))

    def campo(x, y, rotulo, valor, t=26, f="Mono-Bold"):
        d.text((x, y), rotulo, font=fonte(15), fill=(60, 80, 70))
        d.text((x + r.randint(-3, 8), y + 19 + r.randint(-2, 4)), valor, font=fonte(t, f), fill=(25, 25, 35))

    if tipo == "rg_antigo":
        d.text((230, 18), "VÁLIDA EM TODO O TERRITÓRIO NACIONAL", font=fonte(22, "Sans-Bold"), fill=(40, 70, 50))
        meses = r.random() < 0.4
        fmt = (lambda x: f"{x.day:02}/{MESES[x.month - 1]}/{x.year}") if meses else br
        # Rótulo à esquerda do valor, como no modelo antigo.
        def linha(x, y, rotulo, valor, dx):
            for i, parte in enumerate(rotulo.split("\n")):
                d.text((x, y + i * 16), parte, font=fonte(15), fill=(60, 80, 70))
            d.text((x + dx, y + r.randint(-4, 5)), valor, font=fonte(25, "Mono-Bold"), fill=(25, 25, 35))
        linha(40, 75, "REGISTRO\nGERAL", p["numero"], 100)
        linha(560, 75, "DATA DE\nEXPEDIÇÃO", fmt(p["emissao"]), 120)
        linha(40, 135, "NOME", p["nome"], 100)
        linha(40, 200, "FILIAÇÃO", p["pai"], 100)
        d.text((140, 235), p["mae"], font=fonte(25, "Mono-Bold"), fill=(25, 25, 35))
        linha(40, 310, "NATURALIDADE", p["cidade"], 140)
        linha(560, 310, "DATA DE\nNASCIMENTO", fmt(p["nasc"]), 120)
        registro = p["nasc"] + timedelta(days=r.randint(1, 50))
        linha(40, 380, "DOC ORIGEM", f"C.NASC LV {r.randint(10, 99)} FL {r.randint(10, 99)} {br(registro) if r.random() < 0.3 else ''}", 140)
        linha(40, 450, "CPF", p["cpf"], 100)
        d.text((60, 620), "LEI Nº 7.116 DE 29/08/83", font=fonte(17), fill=(60, 80, 70))
    elif tipo == "cin":
        d.text((200, 15), "REPÚBLICA FEDERATIVA DO BRASIL", font=fonte(26, "Sans-Bold"), fill=(40, 70, 50))
        d.text((270, 50), "CARTEIRA DE IDENTIDADE", font=fonte(22, "Sans-Bold"), fill=(40, 70, 50))
        d.rectangle((40, 110, 300, 460), fill=(180, 185, 185))
        campo(330, 105, "Nome / Name", p["nome"], f="Sans-Bold")
        campo(330, 185, "Registro Geral - CPF / Personal Number", p["cpf"], f="Sans-Bold")
        campo(330, 265, "Data de Nascimento / Date of Birth", br(p["nasc"]), f="Sans-Bold")
        campo(700, 265, "Nacionalidade / Nationality", "BRA", f="Sans-Bold")
        campo(330, 345, "Naturalidade / Place of Birth", p["cidade"], f="Sans-Bold")
        campo(700, 345, "Data de Validade / Expiry", br(p["validade"]), f="Sans-Bold")
    else:
        d.text((200, 12), "REPÚBLICA FEDERATIVA DO BRASIL", font=fonte(24, "Sans-Bold"), fill=(40, 70, 50))
        d.text((180, 44), "CARTEIRA NACIONAL DE HABILITAÇÃO", font=fonte(24, "Sans-Bold"), fill=(40, 70, 50))
        d.rectangle((40, 160, 280, 480), fill=(180, 185, 180))
        habil = p["nasc"] + timedelta(days=18 * 366)
        habil = min(habil, p["emissao"])
        if tipo == "cnh_antiga":
            campo(40, 90, "NOME", p["nome"])
            campo(320, 160, "DOC. IDENTIDADE / ÓRG. EMISSOR / UF", f"{p['numero']} SSP SP")
            campo(320, 230, "CPF", p["cpf"], 24)
            campo(640, 230, "DATA NASCIMENTO", br(p["nasc"]), 24)
            campo(320, 300, "FILIAÇÃO", p["pai"], 24)
            d.text((325, 350), p["mae"], font=fonte(24, "Mono-Bold"), fill=(25, 25, 35))
            campo(40, 500, "Nº REGISTRO", p["numero"])
            campo(320, 500, "VALIDADE", br(p["validade"]))
            campo(640, 500, "1ª HABILITAÇÃO", br(habil))
            campo(320, 590, "DATA EMISSÃO", br(p["emissao"]))
        else:
            campo(40, 90, "2 e 1 NOME E SOBRENOME", p["nome"], 24)
            campo(700, 90, "1ª HABILITAÇÃO", br(habil), 24)
            campo(320, 160, "3 DATA, LOCAL E UF DE NASCIMENTO", f"{br(p['nasc'])}, {p['cidade']}", 24)
            campo(320, 230, "4a DATA EMISSÃO", br(p["emissao"]), 24)
            campo(620, 230, "4b VALIDADE", br(p["validade"]), 24)
            campo(320, 300, "4c DOC IDENTIDADE / ÓRG EMISSOR / UF", f"{p['numero']} SSP SP", 24)
            campo(320, 370, "4d CPF", p["cpf"], 24)
            campo(320, 440, "NACIONALIDADE", "BRASILEIRO", 24)
            campo(320, 510, "FILIAÇÃO", p["pai"], 24)
            n, v = p["nasc"].strftime("%y%m%d"), p["validade"].strftime("%y%m%d")
            l1 = f"I<BRA{p['numero']}{digito(p['numero'])}".ljust(30, "<")
            l2 = f"{n}{digito(n)}M{v}{digito(v)}BRA".ljust(29, "<")
            l2 += digito(l1[5:] + l2[:7] + l2[8:15] + l2[18:])
            partes = p["nome"].split()
            l3 = ("<".join(partes[1:]) + "<<" + partes[0]).ljust(30, "<")[:30]
            for i, l in enumerate((l1, l2, l3)):
                d.text((60, 1060 + i * 48), l, font=fonte(46, "Mono-Regular"), fill=(20, 20, 25))
    return cv2.cvtColor(np.array(im), cv2.COLOR_RGB2BGR)


def fotografar(r, im, qualidade):
    """Mesa, perspectiva, sombra, reflexo, desfoque, ruído, giro e compressão."""
    q = FOTOS.index(qualidade)
    h, w = im.shape[:2]
    escala = [1.25, 1.0, 0.72][q] * r.uniform(0.92, 1.08)
    W, H = int(w * escala * 1.25), int(h * escala * 1.3)
    torto = [0.02, 0.05, 0.08][q]
    base = [(0.1, 0.12), (0.9, 0.12), (0.9, 0.88), (0.1, 0.88)]
    dst = np.float32([((x + r.uniform(-torto, torto)) * W, (y + r.uniform(-torto, torto)) * H) for x, y in base])
    M = cv2.getPerspectiveTransform(np.float32([(0, 0), (w, 0), (w, h), (0, h)]), dst)
    mesa = tuple(r.randint(50, 150) for _ in range(3))
    foto = cv2.warpPerspective(im, M, (W, H), flags=cv2.INTER_AREA, borderValue=mesa)
    luz = np.full((H // 4, W // 4), r.uniform(0.75, 1.0), np.float32)
    luz *= np.linspace(1, 1 - [0.1, 0.3, 0.5][q], W // 4, dtype=np.float32)[None]
    if q and r.random() < 0.6:
        brilho = np.zeros_like(luz)
        cv2.circle(brilho, (r.randint(0, W // 4), r.randint(0, H // 4)), H // 22, [0, 0.8, 1.5][q], -1)
        luz += cv2.GaussianBlur(brilho, (0, 0), H / 60)
    foto = cv2.multiply(foto, cv2.merge([cv2.resize(luz, (W, H))] * 3), dtype=cv2.CV_8U)
    foto = cv2.GaussianBlur(foto, (0, 0), [0.6, 1.1, 1.6][q])
    if q == 2:
        n = r.choice([3, 5])
        foto = cv2.filter2D(foto, -1, np.eye(n, dtype=np.float32) / n)
    ruido = np.random.default_rng(r.randrange(2**32)).normal(0, [2, 5, 9][q], foto.shape)
    foto = np.clip(foto + ruido, 0, 255).astype(np.uint8)
    if r.random() < 0.25:
        foto = cv2.rotate(foto, r.choice([0, 1, 2]))
    return cv2.imencode(".jpg", foto, [cv2.IMWRITE_JPEG_QUALITY, [90, 70, 45][q]])[1].tobytes()


def caso(semente, tipo, qualidade):
    r = random.Random(f"{semente}-{tipo}-{qualidade}")
    p = pessoa(r, tipo)
    return p, fotografar(r, documento(r, tipo, p), qualidade)
