-- Monitoria do servidor. Nada aqui diz de quem foi um pedido, e tudo some depois de 30 dias.

-- Pedidos ao servidor (route) e do servidor aos serviços de fora (service), somados a cada 5 minutos.
CREATE TABLE monitor_calls (
    slot    timestamptz NOT NULL,
    kind    text NOT NULL CHECK (kind IN ('route', 'service')),
    name    text NOT NULL,
    outcome smallint NOT NULL,
    -- Faixa de duração: a posição em LIMITS, em monitor/mod.rs.
    speed   smallint NOT NULL,
    total   bigint NOT NULL,
    PRIMARY KEY (slot, kind, name, outcome, speed)
);

-- Como a máquina estava a cada minuto. A falta de linhas mostra quando o servidor ficou fora do ar.
CREATE TABLE monitor_samples (
    at             timestamptz PRIMARY KEY DEFAULT now(),
    online         int NOT NULL,
    db_ms          real NOT NULL,
    db_busy        int NOT NULL,
    cpu            real,
    memory_used    bigint,
    memory_total   bigint,
    process_memory bigint,
    disk_used      bigint,
    disk_total     bigint
);

-- Avisos e erros do log, sem dados pessoais e agrupados quando se repetem.
CREATE TABLE monitor_problems (
    id       text PRIMARY KEY,
    level    text NOT NULL CHECK (level IN ('error', 'warn')),
    source   text NOT NULL,
    place    text NOT NULL,
    message  text NOT NULL,
    total    bigint NOT NULL,
    first_at timestamptz NOT NULL,
    last_at  timestamptz NOT NULL
);
CREATE INDEX monitor_problems_last ON monitor_problems (last_at);
