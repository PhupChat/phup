-- O que a Play Store e a App Store disseram do app na última consulta, para o painel.

CREATE TABLE store_status (
    store      text PRIMARY KEY CHECK (store IN ('play', 'apple')),
    -- As versões, no formato de Release, em stores/mod.rs.
    releases   jsonb NOT NULL DEFAULT '[]',
    rating     real,
    ratings    bigint,
    -- A última consulta que deu certo.
    checked_at timestamptz,
    -- Por que a última não deu: a loja recusou o acesso ou não respondeu.
    problem    text CHECK (problem IN ('refused', 'failed')),
    detail     text
);

-- Avaliações com comentário, sem o nome de quem escreveu. O Google só entrega as da última semana.
CREATE TABLE store_reviews (
    store      text NOT NULL CHECK (store IN ('play', 'apple')),
    id         text NOT NULL,
    rating     smallint NOT NULL,
    title      text,
    body       text NOT NULL,
    version    text,
    replied    boolean NOT NULL,
    written_at timestamptz NOT NULL,
    PRIMARY KEY (store, id)
);
CREATE INDEX store_reviews_written ON store_reviews (written_at);
