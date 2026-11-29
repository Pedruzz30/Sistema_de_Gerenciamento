-- Recibo opcional para replay exato de operacoes de comandas; registros anteriores ficam intactos.
alter table registros_idempotencia add column if not exists resultado_json varchar(2048);
