-- Navegadores ligados a um celular. O que passa entre os dois é cifrado e não fica guardado.
-- Entrar em outro aparelho encerra a sessão, e os navegadores dela vão junto.
CREATE TABLE browsers (
    id           uuid PRIMARY KEY,
    session_id   uuid NOT NULL REFERENCES sessions ON DELETE CASCADE,
    token_hash   text NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    last_used_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX browsers_session ON browsers (session_id);
