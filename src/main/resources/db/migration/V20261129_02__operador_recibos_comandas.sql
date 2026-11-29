-- Vincula recibos de comandas ao operador original para recuperacao segura.
alter table registros_idempotencia add column if not exists operador_ru bigint;
