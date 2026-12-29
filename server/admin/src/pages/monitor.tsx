import { keepPreviousData, useQuery } from "@tanstack/react-query"
import { CircleCheckIcon, TriangleAlertIcon } from "lucide-react"
import { useState, type ReactNode } from "react"
import { useSearchParams } from "react-router"
import { Area, AreaChart, Bar, BarChart, CartesianGrid, XAxis, YAxis } from "recharts"

import { Facts, Loading, Nothing, Problem, StatusTabs } from "@/components/common"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card"
import { ChartContainer, ChartTooltip, ChartTooltipContent } from "@/components/ui/chart"
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table"
import { get, type Calls, type Monitor, type MonitorAlert, type ServiceName } from "@/lib/api"
import { formatAgo, formatDateTime, formatDuration, formatMs, formatNumber, formatPercent, formatSize } from "@/lib/format"

const services: Record<ServiceName, [string, string]> = {
  mail: ["E-mail", "códigos de login e denúncias"],
  firebase: ["Firebase", "avisos no Android"],
  apple: ["Apple", "avisos e chamadas no iPhone"],
  turn: ["coturn", "chamadas de voz e vídeo"],
  documents: ["Didit", "documentos e selfies"],
  model: ["Modelo de IA", "respostas dos agentes"],
  search: ["Brave", "pesquisas dos agentes"],
  calendar: ["Google Agenda", "agendas ligadas aos agentes"],
  rates: ["Banco Central", "índices para os agentes"],
  play_store: ["Google Play", "a tela Lojas"],
  app_store: ["App Store", "a tela Lojas"],
}

const periods: [string, string][] = [
  ["hour", "1 hora"],
  ["day", "24 horas"],
  ["week", "7 dias"],
  ["month", "30 dias"],
]

/** A distância entre os pontos, em segundos, em cada período. */
const steps: Record<number, string> = { 300: "5 minutos", 1800: "30 minutos", 10800: "3 horas", 43200: "12 horas" }

function describeAlert(alert: MonitorAlert): [string, string] {
  switch (alert.kind) {
    case "disk":
      return [`Disco com ${alert.percent}% ocupado`, "Se encher, o banco para de gravar e as mensagens deixam de sair. Libere espaço ou aumente o disco."]
    case "memory":
      return [`Memória com ${alert.percent}% em uso`, "Média dos últimos 10 minutos. Se acabar, o sistema encerra o servidor ou o banco."]
    case "cpu":
      return [`Processador com ${alert.percent}% em uso`, "Média dos últimos 10 minutos. O app pode ficar lento."]
    case "database":
      return ["O banco está lento", `Uma consulta vazia leva ${formatMs(alert.ms)}, na média dos últimos 10 minutos.`]
    case "requests":
      return [
        `${formatNumber(alert.failed)} de ${formatNumber(alert.total)} pedidos falharam no servidor`,
        "Nos últimos 15 minutos. Veja a causa em Avisos e erros.",
      ]
    case "service":
      return [
        `${services[alert.name][0]} não está respondendo`,
        `As últimas ${formatNumber(alert.failures)} tentativas falharam. Afeta: ${services[alert.name][1]}.`,
      ]
  }
}

export function MonitorPage() {
  const [params, setParams] = useSearchParams()
  const asked = params.get("periodo")
  const period = periods.some(([key]) => key === asked) ? asked! : "day"
  const { data, error, refetch } = useQuery({
    queryKey: ["monitor", period],
    queryFn: () => get<Monitor>(`/monitor?period=${period}`),
    placeholderData: keepPreviousData,
    refetchInterval: 60_000,
  })
  if (error && !data) return <Problem error={error} onRetry={refetch} />
  if (!data) return <Loading />
  const { requests } = data
  const failedShare = (100 * requests.failed) / requests.total
  return (
    <>
      <div className="flex flex-col gap-2 md:flex-row md:items-center md:justify-between">
        <StatusTabs value={period} options={periods} onChange={(value) => setParams({ periodo: value }, { replace: true })} />
        <p className="text-sm text-muted-foreground">
          Só totais, guardados por 30 dias.
          {data.since && ` Contagem iniciada em ${formatDateTime(data.since)}.`}
        </p>
      </div>
      {error && <Problem error={error} onRetry={refetch} />}
      <Alerts alerts={data.alerts} />
      <div className="grid grid-cols-2 gap-3 md:gap-4 lg:grid-cols-4">
        <Stat label="Tempo no ar" value={data.available === null ? "–" : formatPercent(data.available)}>
          reiniciado há {formatDuration(data.uptime)}
        </Stat>
        <Stat label="Pedidos" value={formatNumber(requests.total)}>
          {formatNumber(requests.refused)} recusados ou interrompidos
        </Stat>
        <Stat label="Falhas do servidor" value={formatNumber(requests.failed)}>
          {requests.total > 0 ? `${failedShare < 0.1 && failedShare > 0 ? "menos de 0,1%" : formatPercent(failedShare)} dos pedidos` : "nenhum pedido"}
        </Stat>
        <Stat label="95% respondidos em até" value={formatMs(requests.slow)}>
          metade em até {formatMs(requests.typical)}
        </Stat>
      </div>
      <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
        <Series data={data} title="Pedidos" pick={(p) => p.total} format={formatNumber} kind="bar" />
        <Series data={data} title="Falhas do servidor" pick={(p) => p.failed} format={formatNumber} kind="bar" color="var(--destructive)" />
        <Series data={data} title="Tempo de resposta" detail="95% dos pedidos em até" pick={(p) => p.slow} format={formatMs} />
        <Series data={data} title="Contas conectadas" detail="Maior número em cada ponto" pick={(p) => p.sample.online} format={formatNumber} />
        <Series data={data} title="Processador" detail="Máquina inteira" pick={(p) => p.sample.cpu} format={formatPercent} max={100} />
        <Series data={data} title="Memória" detail="Máquina inteira" pick={(p) => p.sample.memory} format={formatPercent} max={100} />
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <Services services={data.services} />
        <div className="flex flex-col gap-4">
          <Machine latest={data.latest} />
          <Gaps gaps={data.gaps} />
        </div>
      </div>
      <Problems problems={data.problems} />
      <Routes routes={data.routes} />
    </>
  )
}

function Alerts({ alerts }: { alerts: MonitorAlert[] }) {
  if (alerts.length === 0) {
    return (
      <Alert>
        <CircleCheckIcon />
        <AlertTitle>Nada pede atenção agora</AlertTitle>
      </Alert>
    )
  }
  return alerts.map((alert) => {
    const [title, text] = describeAlert(alert)
    return (
      <Alert key={title} variant="destructive">
        <TriangleAlertIcon />
        <AlertTitle className="line-clamp-none">{title}</AlertTitle>
        <AlertDescription>{text}</AlertDescription>
      </Alert>
    )
  })
}

function Stat({ label, value, children }: { label: string; value: string; children: ReactNode }) {
  return (
    <Card className="gap-1 px-4 py-4">
      <p className="text-sm text-muted-foreground">{label}</p>
      <p className="font-heading text-2xl font-semibold md:text-3xl">{value}</p>
      <p className="text-sm text-muted-foreground">{children}</p>
    </Card>
  )
}

const hour = new Intl.DateTimeFormat("pt-BR", { hour: "2-digit", minute: "2-digit" })
const day = new Intl.DateTimeFormat("pt-BR", { day: "numeric", month: "short" })

/** O próximo valor fácil de ler: 1, 2, 5, 10, 20, 50... */
function roundUp(value: number) {
  if (value <= 1) return 1
  const power = 10 ** Math.floor(Math.log10(value))
  return power * [1, 2, 2.5, 5, 10].find((n) => n * power >= value && Number.isInteger(n * power))!
}

function Series(props: {
  data: Monitor
  title: string
  detail?: string
  pick: (point: Monitor["series"][number]) => number | null
  format: (value: number) => string
  kind?: "bar" | "area"
  color?: string
  max?: number
}) {
  const { data, format, color = "var(--chart-1)" } = props
  const points = data.series.map((point) => ({ at: point.at, value: props.pick(point) }))
  const values = points.flatMap(({ value }) => (value === null ? [] : [value]))
  const most = Math.max(0, ...values)
  const last = values.at(-1)
  const tick = (props.max ?? 0) / 4 || roundUp(most / 4)
  const axes = (
    <>
      <CartesianGrid vertical={false} />
      <XAxis
        dataKey="at"
        tickLine={false}
        axisLine={false}
        tickMargin={8}
        minTickGap={32}
        tickFormatter={(at: number) => (data.step < 10_800 ? hour : day).format(at)}
      />
      <YAxis
        width={60}
        tickLine={false}
        axisLine={false}
        domain={[0, 4 * tick]}
        ticks={[0, 1, 2, 3, 4].map((i) => i * tick)}
        tickFormatter={format}
      />
      <ChartTooltip
        content={
          <ChartTooltipContent
            labelFormatter={(_, items) => formatDateTime(items[0]?.payload.at)}
            formatter={(value) => <span className="font-medium tabular-nums">{format(Number(value))}</span>}
          />
        }
      />
    </>
  )
  return (
    <Card>
      <CardHeader>
        <CardTitle>{props.title}</CardTitle>
        <CardDescription>{props.detail ?? `A cada ${steps[data.step]}`}</CardDescription>
      </CardHeader>
      <CardContent>
        {last === undefined ? (
          <p className="text-sm text-muted-foreground">Ainda sem dados neste período.</p>
        ) : (
          <ChartContainer
            config={{ value: { label: props.title, color } }}
            className="aspect-auto h-40 w-full"
            role="img"
            aria-label={`${props.title}. Maior valor: ${format(most)}. Último: ${format(last)}.`}
          >
            {props.kind === "bar" ? (
              <BarChart data={points} margin={{ left: 0, right: 0, top: 8 }}>
                {axes}
                <Bar dataKey="value" fill="var(--color-value)" radius={[4, 4, 0, 0]} maxBarSize={24} isAnimationActive={false} />
              </BarChart>
            ) : (
              <AreaChart data={points} margin={{ left: 0, right: 0, top: 8 }}>
                {axes}
                {/* Um ponto entre dois vazios não forma linha: o círculo o mantém à vista. */}
                <Area
                  dataKey="value"
                  type="linear"
                  stroke="var(--color-value)"
                  strokeWidth={2}
                  fill="var(--color-value)"
                  fillOpacity={0.1}
                  dot={values.length < 3 ? { r: 4, fillOpacity: 1 } : false}
                  isAnimationActive={false}
                />
              </AreaChart>
            )}
          </ChartContainer>
        )}
      </CardContent>
    </Card>
  )
}

function Services({ services: list }: { services: Monitor["services"] }) {
  return (
    <Card>
      <CardHeader>
        <CardTitle>Serviços de fora</CardTitle>
        <CardDescription>O resultado dos pedidos que o servidor fez a cada um no período.</CardDescription>
      </CardHeader>
      <CardContent>
        <ul className="flex flex-col gap-4">
          {list.map((service) => {
            const [label, detail] = services[service.name]
            return (
              <li key={service.name} className="flex items-center justify-between gap-4">
                <div className="min-w-0">
                  <p className="font-medium">{label}</p>
                  <p className="text-sm text-muted-foreground">
                    {service.total === 0
                      ? detail
                      : `${formatNumber(service.total)} ${service.total === 1 ? "pedido" : "pedidos"}, 95% em até ${formatMs(service.slow)}`}
                  </p>
                </div>
                <Badge variant={service.down ? "destructive" : service.total === 0 ? "outline" : "secondary"}>
                  {service.down
                    ? "Sem resposta"
                    : service.total === 0
                      ? "Sem uso"
                      : service.failed === 0
                        ? "Sem falhas"
                        : `${formatNumber(service.failed)} ${service.failed === 1 ? "falha" : "falhas"}`}
                </Badge>
              </li>
            )
          })}
        </ul>
      </CardContent>
    </Card>
  )
}

function Machine({ latest }: { latest: Monitor["latest"] }) {
  const share = (used: number | null, total: number | null) =>
    used === null || !total ? "sem leitura" : `${formatSize(used)} de ${formatSize(total)} (${formatPercent((100 * used) / total)})`
  return (
    <Card>
      <CardHeader>
        <CardTitle>Máquina agora</CardTitle>
        <CardDescription>Inclui tudo o que roda nela, não só o Phup.</CardDescription>
      </CardHeader>
      <CardContent>
        {latest ? (
          <Facts
            items={[
              ["Disco", share(latest.disk_used, latest.disk_total)],
              ["Memória", share(latest.memory_used, latest.memory_total)],
              ["Memória do servidor do Phup", latest.process_memory === null ? "sem leitura" : formatSize(latest.process_memory)],
              ["Processador", latest.cpu === null ? "sem leitura" : formatPercent(latest.cpu)],
              ["Resposta do banco", formatMs(latest.db_ms)],
              ["Conexões do banco em uso", `${formatNumber(latest.db_busy)} de 10`],
            ]}
          />
        ) : (
          <p className="text-sm text-muted-foreground">A primeira leitura sai em até um minuto.</p>
        )}
      </CardContent>
    </Card>
  )
}

function Gaps({ gaps }: { gaps: Monitor["gaps"] }) {
  return (
    <Card>
      <CardHeader>
        <CardTitle>Fora do ar</CardTitle>
        <CardDescription>Mais de 3 minutos sem o servidor ou o banco responder.</CardDescription>
      </CardHeader>
      <CardContent>
        {gaps.length === 0 ? (
          <p className="text-sm text-muted-foreground">Nenhuma vez no período.</p>
        ) : (
          <Facts items={gaps.slice(0, 10).map((gap) => [formatDateTime(gap.from), formatDuration((gap.to - gap.from) / 1000)])} />
        )}
      </CardContent>
      {gaps.length > 10 && <CardFooter className="text-sm text-muted-foreground">E outras {formatNumber(gaps.length - 10)} antes.</CardFooter>}
    </Card>
  )
}

function Problems({ problems }: { problems: Monitor["problems"] }) {
  const { shown, more } = useMore(problems, 10)
  return (
    <Card className="gap-0 overflow-hidden pb-0">
      <CardHeader className="pb-4">
        <CardTitle>Avisos e erros</CardTitle>
        <CardDescription>Do log do servidor. O que pode ser de alguém vira "…" antes de ser guardado.</CardDescription>
      </CardHeader>
      {problems.length === 0 ? (
        <Nothing title="Nenhum aviso ou erro no período" />
      ) : (
        <ul className="divide-y border-t">
          {shown.map((problem) => (
            <li key={problem.id} className="flex flex-col gap-1 px-4 py-3 sm:flex-row sm:items-start sm:justify-between sm:gap-6 md:px-6">
              <div className="min-w-0">
                <p className="break-words">{problem.message}</p>
                <p className="mt-1 flex flex-wrap items-center gap-2 text-sm break-all text-muted-foreground">
                  <Badge variant={problem.level === "error" ? "destructive" : "secondary"}>{problem.level === "error" ? "Erro" : "Aviso"}</Badge>
                  {problem.place || problem.source}
                </p>
              </div>
              <p className="shrink-0 text-sm text-muted-foreground sm:text-right">
                {formatNumber(problem.total)} {problem.total === 1 ? "vez" : "vezes"}, {problem.total === 1 ? "" : "a última "}
                {formatAgo(problem.last_at)}
                {problem.total > 1 && (
                  <>
                    <br />
                    desde {formatDateTime(problem.first_at)}
                  </>
                )}
              </p>
            </li>
          ))}
        </ul>
      )}
      {more}
    </Card>
  )
}

function Routes({ routes }: { routes: (Calls & { name: string })[] }) {
  const { shown, more } = useMore(routes, 10)
  return (
    <Card className="gap-0 overflow-hidden pb-0">
      <CardHeader className="pb-4">
        <CardTitle>Pedidos por rota</CardTitle>
        <CardDescription>As que mais falharam primeiro, depois as mais usadas.</CardDescription>
      </CardHeader>
      {routes.length === 0 ? (
        <Nothing title="Nenhum pedido no período" />
      ) : (
        <Table className="border-t">
          <TableHeader>
            <TableRow>
              <TableHead className="pl-4 md:pl-6">Rota</TableHead>
              <TableHead className="text-right">Pedidos</TableHead>
              <TableHead className="text-right">Recusados</TableHead>
              <TableHead className="text-right">Falhas</TableHead>
              <TableHead className="pr-4 text-right md:pr-6">95% em até</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {shown.map((route) => (
              <TableRow key={route.name}>
                <TableCell className="pl-4 md:pl-6">{route.name}</TableCell>
                <TableCell className="text-right tabular-nums">{formatNumber(route.total)}</TableCell>
                <TableCell className="text-right tabular-nums">{formatNumber(route.refused)}</TableCell>
                <TableCell className={`text-right tabular-nums ${route.failed > 0 ? "font-semibold text-destructive" : ""}`}>
                  {formatNumber(route.failed)}
                </TableCell>
                <TableCell className="pr-4 text-right tabular-nums md:pr-6">{formatMs(route.slow)}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {more}
    </Card>
  )
}

/** Começa com poucos itens e mostra o resto a pedido. */
function useMore<T>(items: T[], few: number) {
  const [all, setAll] = useState(false)
  return {
    shown: all ? items : items.slice(0, few),
    more: items.length > few && (
      <div className="border-t px-4 py-3 md:px-6">
        <Button variant="outline" size="sm" onClick={() => setAll(!all)}>
          {all ? "Mostrar menos" : `Mostrar todos (${formatNumber(items.length)})`}
        </Button>
      </div>
    ),
  }
}
