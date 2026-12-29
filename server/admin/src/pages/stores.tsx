import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import { ExternalLinkIcon, RefreshCwIcon, StarIcon, TriangleAlertIcon } from "lucide-react"
import type { ComponentProps, ReactNode } from "react"
import { useSearchParams } from "react-router"
import { toast } from "sonner"

import { Loading, Nothing, Problem, StatusTabs } from "@/components/common"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card"
import { get, post, type Stage, type Store, type StoreName, type StoreRelease, type StoreReview, type Stores } from "@/lib/api"
import { formatAgo, formatDate, formatDateTime, formatNumber } from "@/lib/format"

const stores: Record<StoreName, { label: string; site: string; url: string; testing: string }> = {
  play: { label: "Google Play", site: "Play Console", url: "https://play.google.com/console", testing: "Teste interno" },
  apple: {
    label: "App Store",
    site: "App Store Connect",
    url: "https://appstoreconnect.apple.com/apps/6852448110",
    testing: "TestFlight",
  },
}

type Look = ComponentProps<typeof Badge>["variant"]

const stages: Record<Stage, [string, Look]> = {
  draft: ["Em preparação", "outline"],
  not_sent: ["Falta enviar para revisão", "destructive"],
  waiting: ["Na fila da revisão", "secondary"],
  review: ["Em revisão", "secondary"],
  rejected: ["Recusada", "destructive"],
  withdrawn: ["Retirada da revisão", "outline"],
  approved: ["Aprovada, falta liberar", "destructive"],
  processing: ["Em processamento", "secondary"],
  live: ["No ar", "default"],
  unknown: ["Veja no site da loja", "outline"],
}

/** No teste não há revisão da loja: a versão só fica pronta ou falha. */
function describeStage({ track, stage }: StoreRelease): [string, Look] {
  if (track === "testing" && stage === "live") return ["Disponível", "secondary"]
  if (track === "testing" && stage === "rejected") return ["Falhou", "destructive"]
  return stages[stage]
}

const filters: [string, string][] = [
  ["", "Todas"],
  ["play", "Google Play"],
  ["apple", "App Store"],
  ["baixas", "Até 3 estrelas"],
]

const decimal = new Intl.NumberFormat("pt-BR", { minimumFractionDigits: 1, maximumFractionDigits: 1 })

export function StoresPage() {
  const client = useQueryClient()
  const { data, error, refetch } = useQuery({ queryKey: ["stores"], queryFn: () => get<Stores>("/stores"), refetchInterval: 60_000 })
  const refresh = useMutation({
    mutationFn: () => post<Stores>("/stores/refresh"),
    onSuccess: (fresh) => {
      client.setQueryData(["stores"], fresh)
      client.invalidateQueries({ queryKey: ["overview"] })
    },
    onError: (error) => toast.error(error.message),
  })
  if (error && !data) return <Problem error={error} onRetry={refetch} />
  if (!data) return <Loading />
  return (
    <>
      <div className="flex flex-col gap-2 md:flex-row md:items-center md:justify-between">
        <p className="text-sm text-muted-foreground">Consultadas a cada 15 minutos. Para publicar ou responder, abra o site da loja.</p>
        {data.stores.some((store) => store.configured) && (
          <Button variant="outline" size="sm" className="self-start" disabled={refresh.isPending} onClick={() => refresh.mutate()}>
            <RefreshCwIcon className={refresh.isPending ? "animate-spin" : ""} />
            Consultar agora
          </Button>
        )}
      </div>
      {error && <Problem error={error} onRetry={refetch} />}
      <div className="grid items-start gap-4 lg:grid-cols-2">
        {data.stores.map((store) => (
          <StoreCard key={store.store} store={store} account={data.play_account} />
        ))}
      </div>
      <Reviews reviews={data.reviews} />
    </>
  )
}

function StoreCard({ store, account }: { store: Store; account: string | null }) {
  const { label, site, url, testing } = stores[store.store]
  const known = store.checked_at !== null || store.releases.length > 0
  return (
    <Card>
      <CardHeader>
        <CardTitle>{label}</CardTitle>
        <CardDescription>
          {!store.configured ? "Não ligada" : store.checked_at ? `Vista ${formatAgo(store.checked_at)}` : "Ainda sem uma consulta completa"}
        </CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        <Trouble store={store} account={account} />
        {store.configured && known && (
          <>
            {store.rating !== null && store.ratings !== null && (
              <p className="flex items-center gap-2">
                <StarIcon className="size-5 fill-current text-chart-1" aria-hidden />
                <span className="font-heading text-2xl font-semibold">{decimal.format(store.rating)}</span>
                <span className="text-sm text-muted-foreground">
                  de 5, com {formatNumber(store.ratings)} {store.ratings === 1 ? "nota" : "notas"} no Brasil
                </span>
              </p>
            )}
            <Releases title="Na loja" releases={store.releases.filter((r) => r.track === "production")} empty="Nenhuma versão na loja." />
            <Releases title={testing} releases={store.releases.filter((r) => r.track === "testing")} empty="Nenhuma versão em teste." />
          </>
        )}
      </CardContent>
      <CardFooter>
        <Button variant="outline" size="sm" asChild>
          <a href={url} target="_blank" rel="noreferrer">
            Abrir {site}
            <ExternalLinkIcon />
          </a>
        </Button>
      </CardFooter>
    </Card>
  )
}

function Releases({ title, releases, empty }: { title: string; releases: StoreRelease[]; empty: string }) {
  return (
    <section>
      <h3 className="mb-2 text-sm text-muted-foreground">{title}</h3>
      {releases.length === 0 ? (
        <p className="text-sm">{empty}</p>
      ) : (
        <ul className="flex flex-col gap-3">
          {releases.map((release, i) => {
            const [label, look] = describeStage(release)
            return (
              <li key={i} className="flex items-center justify-between gap-4">
                <div className="min-w-0">
                  <p className="font-medium break-words">{release.name || "Sem nome"}</p>
                  {release.since && <p className="text-sm text-muted-foreground">desde {formatDateTime(release.since)}</p>}
                </div>
                <Badge variant={look}>{label}</Badge>
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}

/** O que falta para a loja aparecer, com os passos para resolver. */
function Trouble({ store, account }: { store: Store; account: string | null }) {
  if (store.configured && store.problem === null) return null
  if (store.problem === "failed" && store.configured) {
    return (
      <Warning title="A última consulta falhou">
        <p>O que aparece aqui é da consulta anterior. O motivo está em Monitoria, em Avisos e erros.</p>
      </Warning>
    )
  }
  const refused = store.configured && (
    <>
      <p>Se já fez isso, espere alguns minutos e consulte de novo.</p>
      {store.detail && <p className="break-words">Resposta da loja: {store.detail}</p>}
    </>
  )
  if (store.store === "play") {
    return (
      <Warning title={store.configured ? "O Google recusou o acesso" : "Falta ligar a Play Store"}>
        {account ? (
          <>
            <p>
              No Play Console, em Usuários e permissões, convide <strong className="break-words">{account}</strong> só para o Phup, com as permissões de
              ver informações do app e de responder a avaliações. O Google exige a segunda até para ler.
            </p>
            {refused}
          </>
        ) : (
          <p>Preencha a variável FCM_SERVICE_ACCOUNT no Dokploy. É a mesma conta dos avisos no Android.</p>
        )}
      </Warning>
    )
  }
  return (
    <Warning title={store.configured ? "A Apple recusou o acesso" : "Falta ligar a App Store"}>
      <p>
        Na App Store Connect, em Usuários e acesso &gt; Integrações, crie uma chave de equipe com o acesso Developer. No Dokploy, preencha APPSTORE_KEY
        (o arquivo .p8 em base64), APPSTORE_KEY_ID e APPSTORE_ISSUER_ID.
      </p>
      {refused}
    </Warning>
  )
}

function Warning({ title, children }: { title: string; children: ReactNode }) {
  return (
    <Alert>
      <TriangleAlertIcon />
      <AlertTitle className="line-clamp-none">{title}</AlertTitle>
      <AlertDescription>{children}</AlertDescription>
    </Alert>
  )
}

function Reviews({ reviews }: { reviews: StoreReview[] }) {
  const [params, setParams] = useSearchParams()
  const filter = params.get("filtro") ?? ""
  const shown = reviews.filter((review) => (filter === "baixas" ? review.rating <= 3 : !filter || review.store === filter))
  return (
    <Card className="gap-0 overflow-hidden pb-0">
      <CardHeader className="pb-4">
        <CardTitle>Avaliações</CardTitle>
        <CardDescription>
          As 200 mais novas, de até um ano. O Google só entrega as que têm comentário e são da última semana, então as anteriores à ligação não aparecem.
        </CardDescription>
        <StatusTabs value={filter} options={filters} onChange={(value) => setParams(value ? { filtro: value } : {}, { replace: true })} />
      </CardHeader>
      {shown.length === 0 ? (
        <Nothing title={reviews.length === 0 ? "Nenhuma avaliação ainda" : "Nenhuma avaliação neste filtro"} />
      ) : (
        <ul className="divide-y border-t">
          {shown.map((review) => (
            <li key={`${review.store} ${review.id}`} className="flex flex-col gap-1 px-4 py-3 md:px-6">
              <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
                <Stars rating={review.rating} />
                <span className="text-sm text-muted-foreground">
                  {stores[review.store].label}, {formatDate(review.written_at)}
                  {review.version && `, versão ${review.version}`}
                </span>
                {review.replied && <Badge variant="outline">Respondida</Badge>}
              </div>
              {review.title && <p className="font-medium break-words">{review.title}</p>}
              <p className="break-words whitespace-pre-line">{review.body}</p>
            </li>
          ))}
        </ul>
      )}
    </Card>
  )
}

function Stars({ rating }: { rating: number }) {
  return (
    <span className="flex" role="img" aria-label={`${rating} de 5 estrelas`}>
      {[1, 2, 3, 4, 5].map((n) => (
        <StarIcon key={n} className={`size-4 ${n <= rating ? "fill-current text-chart-1" : "text-muted-foreground/40"}`} />
      ))}
    </span>
  )
}
