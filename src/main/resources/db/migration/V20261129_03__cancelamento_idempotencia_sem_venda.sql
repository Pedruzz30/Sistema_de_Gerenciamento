-- Uma tentativa de primeiro pedido pode ser invalidada sem criar venda ficticia.
alter table registros_idempotencia drop constraint if exists ck_registros_idempotencia_status;
alter table registros_idempotencia add constraint ck_registros_idempotencia_status
    check (status in ('PROCESSANDO', 'CONCLUIDA', 'CANCELADA'));
