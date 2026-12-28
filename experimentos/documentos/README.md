# Leitura própria de documentos (teste)

Lê a data de nascimento de RG, CIN e CNH no próprio computador, com os modelos do PaddleOCR (pelo RapidOCR, licença Apache 2.0). É um teste para decidir se vale trocar a Didit. O servidor não usa nada daqui.

**Não confere se o documento é verdadeiro.** Os modelos fictícios daqui, com a palavra FICTÍCIO impressa, são aceitos. Também não compara a selfie nem faz prova de vida.

## Testar um documento

As fotos não saem do computador e nada é gravado. Na instalação, os pacotes vêm da internet.

```sh
cd experimentos/documentos
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python leitor.py frente.jpg verso.jpg
```

Para comparar com a Didit, rode o exemplo `documento` do servidor com as mesmas fotos. Ele envia as fotos à Didit e gasta crédito.

## Como decide

Procura a data ao lado do rótulo NASCIMENTO e lê o trecho mais duas vezes. Se houver o código no estilo passaporte (MRZ), usa a data dele, com os dígitos verificadores conferidos. Recusa quando as leituras discordam, quando outra data do documento é anterior ao nascimento ou quando não reconhece o documento.

## Resultado em 28/12/2026

`python avaliar.py 25 5000`: 300 fotos fictícias, com sementes que não foram usadas no ajuste. A avaliação precisa das fontes Liberation, em `/usr/share/fonts/truetype/liberation`.

| Fotos | Certas | Recusadas | Erradas |
| --- | --- | --- | --- |
| Boas (100) | 97 | 3 | 0 |
| Médias (100) | 97 | 3 | 0 |
| Ruins, tremidas e escuras (100) | 5 | 95 | 0 |

Com as mesmas leituras, a regra "a primeira data do texto é o nascimento" errou 75 das 300, e 44 desses erros mudavam a faixa de idade (menos de 13, 13 a 15, 16 a 17, 18 ou mais).

Só no código da CNH nova, o PassportEye (licença MIT, usa o Tesseract) leu as 50 fotos boas e médias e 17 das 25 ruins, sem erro.

Uso: cerca de 530 MB de memória e 400 MB de disco. Cada leitura levou cerca de 3 segundos, com quatro ao mesmo tempo em 4 núcleos.

Os documentos daqui são esquemas limpos, sem plástico, holograma, desgaste nem os modelos de cada estado. Os números servem para comparar regras, não para prever o acerto com documentos reais.
