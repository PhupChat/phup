-- O iPhone tem um segundo endereço, só para as chamadas: por ele a Apple deixa o app tocar mesmo fechado.
ALTER TABLE sessions ADD COLUMN call_token text;
CREATE INDEX sessions_call_token ON sessions (call_token);
