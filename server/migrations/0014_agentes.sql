-- Agentes de IA que participam de grupos. Cada um é uma pessoa a mais no grupo, com chaves próprias,
-- mas quem guarda as chaves é o servidor: por isso, ele lê o que é escrito onde há um agente.
ALTER TABLE users ADD COLUMN agent text;

CREATE TABLE agents (
    user_id     uuid PRIMARY KEY REFERENCES users ON DELETE CASCADE,
    -- Um por grupo: dois agentes conversariam entre si sem parar.
    chat_id     uuid NOT NULL UNIQUE REFERENCES chats ON DELETE CASCADE,
    session_id  uuid NOT NULL REFERENCES sessions ON DELETE CASCADE,
    -- Chaves, conversa recente, anotações e lembretes, cifrados com uma chave que não fica no banco.
    state       bytea NOT NULL,
    -- Milissegundos desde 1970 da próxima vez em que ele tem algo a fazer.
    wake_at     bigint NOT NULL,
    -- Quem está cuidando dele agora, para dois servidores não usarem as mesmas chaves.
    lease       uuid,
    lease_until timestamptz
);
CREATE INDEX agents_wake ON agents (wake_at);

-- Agendas do Google que as pessoas ligaram ao agente de um grupo.
CREATE TABLE agent_calendars (
    agent_id   uuid NOT NULL REFERENCES agents ON DELETE CASCADE,
    user_id    uuid NOT NULL REFERENCES users ON DELETE CASCADE,
    token      bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (agent_id, user_id)
);

-- Uma ligação de agenda pela metade: da ida ao Google até a volta ao app.
CREATE TABLE agent_tickets (
    hash       text PRIMARY KEY,
    agent_id   uuid NOT NULL REFERENCES agents ON DELETE CASCADE,
    user_id    uuid NOT NULL REFERENCES users ON DELETE CASCADE,
    -- Só depois da volta do Google.
    token      bytea,
    expires_at timestamptz NOT NULL DEFAULT now() + interval '10 minutes'
);
