-- Até quando a conta pode ficar sem confirmar a idade. Vazio: a leitura de documentos está
-- desligada, ou a conta é a da revisão da loja.
ALTER TABLE users ADD COLUMN verify_by timestamptz;
