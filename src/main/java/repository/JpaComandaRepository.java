package repository;

import model.Comanda;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface JpaComandaRepository extends JpaRepository<Comanda, Long> {

    Optional<Comanda> findFirstByNumeroAndStatus(int numero, Comanda.Status status);

    Optional<Comanda> findFirstByVendaId(long vendaId);

    List<Comanda> findByStatusOrderByNumeroAsc(Comanda.Status status);

    interface HistoricoLinha {
        long getVendaId();
        int getNumero();
        String getCliente();
        Comanda.Status getStatus();
        java.time.LocalDateTime getAbertaEm();
        java.time.LocalDateTime getFechadaEm();
        Long getAbertaPor();
        model.StatusVenda getStatusVenda();
        Long getFinalizadaPor();
        Long getCanceladaPor();
        java.math.BigDecimal getValorTotal();
    }

    @org.springframework.data.jpa.repository.Query("""
            select c.vendaId as vendaId, c.numero as numero, c.cliente as cliente, c.status as status,
                   c.abertaEm as abertaEm, c.fechadaEm as fechadaEm, c.abertaPor as abertaPor,
                   v.status as statusVenda, v.finalizadaPor as finalizadaPor, v.canceladaPor as canceladaPor,
                   v.valorTotal as valorTotal
            from Comanda c, model.Venda v
            where c.vendaId = v.id and v.filialId = :filialId
              and c.fechadaEm >= :inicio and c.fechadaEm < :fim
              and c.status <> :aberta
              and (:numero is null or c.numero = :numero)
              and (:status is null or c.status = :status)
            order by c.fechadaEm desc, c.id desc
            """)
    org.springframework.data.domain.Slice<HistoricoLinha> buscarHistorico(
            @org.springframework.data.repository.query.Param("filialId") long filialId,
            @org.springframework.data.repository.query.Param("inicio") java.time.LocalDateTime inicio,
            @org.springframework.data.repository.query.Param("fim") java.time.LocalDateTime fim,
            @org.springframework.data.repository.query.Param("numero") Integer numero,
            @org.springframework.data.repository.query.Param("status") Comanda.Status status,
            @org.springframework.data.repository.query.Param("aberta") Comanda.Status aberta,
            org.springframework.data.domain.Pageable pageable);

    long countByStatusAndFechadaEmGreaterThanEqualAndFechadaEmLessThan(Comanda.Status status,
                                                                       java.time.LocalDateTime inicio,
                                                                       java.time.LocalDateTime fim);
}
