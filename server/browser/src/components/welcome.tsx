import { Smartphone } from "lucide-react"
import qrcode from "qrcode-generator"
import { useMemo, type ReactNode } from "react"

import icon from "@/icone.svg"
import { Button } from "@/components/ui"
import { start, useStore } from "@/lib/store"

function Page({ children }: { children: ReactNode }) {
  return (
    <main className="flex min-h-dvh flex-col items-center justify-center gap-8 bg-wall p-6">
      <div className="flex items-center gap-3">
        <img src={icon} alt="" className="size-11" />
        <span className="font-heading text-2xl font-semibold">Phup</span>
      </div>
      <div className="w-full max-w-4xl rounded-3xl bg-card p-8 shadow-sm md:p-12">{children}</div>
    </main>
  )
}

export function Starting() {
  return (
    <main className="flex min-h-dvh items-center justify-center bg-wall">
      <img src={icon} alt="Abrindo o Phup" className="size-16 animate-pulse" />
    </main>
  )
}

export function Elsewhere() {
  return (
    <Page>
      <div className="flex flex-col items-center gap-5 text-center">
        <h1 className="text-2xl font-semibold">O Phup está aberto em outra aba</h1>
        <p className="text-muted-foreground">Ele funciona em uma aba por vez.</p>
        <Button onClick={() => start(true)}>Usar nesta aba</Button>
      </div>
    </Page>
  )
}

export function OnPhone() {
  return (
    <Page>
      <div className="flex flex-col items-center gap-4 text-center">
        <Smartphone className="size-10 text-primary" />
        <h1 className="text-2xl font-semibold">Esta página é para o computador</h1>
        <p className="max-w-md text-muted-foreground">
          No celular, suas conversas ficam no app. Para vê-las em um computador, abra <strong>phup.com.br/web</strong> nele e leia o código pelo
          app, em Você {">"} Phup no navegador.
        </p>
      </div>
    </Page>
  )
}

export function Code() {
  const code = useStore((state) => state.code)
  return (
    <Page>
      <div className="flex flex-col items-center gap-10 md:flex-row md:justify-between">
        <div className="max-w-md">
          <h1 className="text-3xl font-semibold text-balance">Suas conversas também no computador</h1>
          <ol className="mt-6 space-y-4 text-lg">
            {[
              "Abra o Phup no celular",
              <>
                Toque em <strong>Você</strong> e em <strong>Phup no navegador</strong>
              </>,
              <>
                Toque em <strong>Conectar um navegador</strong> e aponte a câmera para o código
              </>,
            ].map((step, at) => (
              <li key={at} className="flex gap-3">
                <span className="flex size-7 shrink-0 items-center justify-center rounded-full bg-secondary text-base font-semibold text-secondary-foreground">
                  {at + 1}
                </span>
                <span>{step}</span>
              </li>
            ))}
          </ol>
          <p className="mt-8 text-sm text-muted-foreground">
            As conversas continuam só no seu celular, e esta página as mostra. Use apenas um computador em que você confia e não mande este código a
            ninguém.
          </p>
        </div>
        <div className="flex size-72 shrink-0 items-center justify-center rounded-2xl bg-white p-3">
          {code ? <QrCode text={code} /> : <p className="animate-pulse text-center text-[#566a84]">Preparando o código...</p>}
        </div>
      </div>
    </Page>
  )
}

function QrCode({ text }: { text: string }) {
  const [path, size] = useMemo(() => {
    const code = qrcode(0, "M")
    code.addData(text)
    code.make()
    const size = code.getModuleCount()
    const dots = []
    for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) if (code.isDark(y, x)) dots.push(`M${x} ${y}h1v1h-1z`)
    return [dots.join(""), size] as const
  }, [text])
  return (
    <svg viewBox={`-1 -1 ${size + 2} ${size + 2}`} role="img" aria-label="Código para ler com o celular" shapeRendering="crispEdges" className="size-full">
      <path d={path} fill="#10233f" />
    </svg>
  )
}
