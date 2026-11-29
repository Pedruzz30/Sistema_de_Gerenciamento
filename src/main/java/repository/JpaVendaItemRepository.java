package repository;

import model.StatusVendaItem;
import model.VendaItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.math.BigDecimal;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JpaVendaItemRepository extends JpaRepository<VendaItem, Long> {

    List<VendaItem> findByVendaIdOrderByIdAsc(long vendaId);

    List<VendaItem> findByVendaIdAndStatusOrderByIdAsc(long vendaId, StatusVendaItem status);

    interface TotaisVenda {
        Long getVendaId();
        BigDecimal getQuantidade();
        BigDecimal getTotal();
    }

    @Query("""
            select i.venda.id as vendaId, sum(i.quantidade) as quantidade, sum(i.subtotal) as total
            from VendaItem i where i.venda.id in :vendas and i.status = :status
            group by i.venda.id
            """)
    List<TotaisVenda> sumarizarPorVendas(@Param("vendas") List<Long> vendas, @Param("status") StatusVendaItem status);
}
