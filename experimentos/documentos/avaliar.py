"""Mede a leitura nos documentos fictícios: python avaliar.py [quantidade] [primeira semente]"""

import json
import re
import sys
import time
from collections import Counter
from concurrent.futures import ProcessPoolExecutor
from datetime import date

import cv2

from gerar import FOTOS, HOJE, TIPOS, caso
from leitor import Leitor, datas_em, nascimento_mrz

leitor = None


def iniciar():
    global leitor
    cv2.setNumThreads(1)
    leitor = Leitor()


def faixa(nascimento: date) -> str:
    anos = HOJE.year - nascimento.year - ((HOJE.month, HOJE.day) < (nascimento.month, nascimento.day))
    return "<13" if anos < 13 else "13-15" if anos < 16 else "16-17" if anos < 18 else "18+"


def medir(args):
    semente, tipo, qualidade = args
    pessoa, foto = caso(semente, tipo, qualidade)
    inicio = time.time()
    r = leitor.ler(foto, hoje=HOJE)
    certa = pessoa["nasc"]
    # A regra simples, para comparar: o código, se houver, ou a primeira data em números.
    primeira = nascimento_mrz(r.textos, HOJE) or next(
        (d for t in r.textos if re.search(r"\d{2}/\d{2}/\d{4}", t) for d in datas_em(t)), None
    )
    resultado = lambda d: "recusada" if d is None else "certa" if d == certa else "errada"
    return {
        "semente": semente, "tipo": tipo, "foto": qualidade, "certa": str(certa),
        "lida": str(r.nascimento), "resultado": resultado(r.nascimento), "motivo": r.motivo,
        "faixa_errada": bool(r.nascimento) and faixa(r.nascimento) != faixa(certa),
        "primeira": resultado(primeira),
        "primeira_faixa_errada": bool(primeira) and faixa(primeira) != faixa(certa),
        "segundos": round(time.time() - inicio, 2),
    }


if __name__ == "__main__":
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 20
    primeira = int(sys.argv[2]) if len(sys.argv) > 2 else 1000
    casos = [(s, t, q) for t in TIPOS for q in FOTOS for s in range(primeira, primeira + n)]
    with ProcessPoolExecutor(4, initializer=iniciar) as grupo:
        tudo = list(grupo.map(medir, casos))
    with open("resultado.json", "w") as f:
        json.dump(tudo, f, indent=1)
    for chave in ("tipo", "foto"):
        for valor in dict.fromkeys(x[chave] for x in tudo):
            grupo = [x for x in tudo if x[chave] == valor]
            print(valor, len(grupo), dict(Counter(x["resultado"] for x in grupo)),
                  "| primeira data:", dict(Counter(x["primeira"] for x in grupo)))
    print("total", len(tudo), dict(Counter(x["resultado"] for x in tudo)),
          "faixa errada:", sum(x["faixa_errada"] for x in tudo),
          "| primeira data:", dict(Counter(x["primeira"] for x in tudo)),
          "faixa errada:", sum(x["primeira_faixa_errada"] for x in tudo))
    print("motivos", dict(Counter(x["motivo"] for x in tudo if x["motivo"])))
    s = sorted(x["segundos"] for x in tudo)
    print("segundos: mediana", s[len(s) // 2], "p95", s[int(len(s) * 0.95)])
