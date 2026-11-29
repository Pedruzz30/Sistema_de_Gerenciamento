package repository;

import model.VendaItem;

import java.util.List;
import java.util.Optional;

public interface VendaItemRepository {

    VendaItem salvar(VendaItem item);

    Optional<VendaItem> buscarPorId(long id);

    List<VendaItem> listarPorVenda(long vendaId);

    List<VendaItem> listarAtivosPorVenda(long vendaId);

    record Totais(java.math.BigDecimal quantidade, java.math.BigDecimal total) {
        public static final Totais ZERO = new Totais(java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO);
    }

    /** Adaptadores persistentes agregam em lote; implementações em memória mantêm o contrato. */
    default java.util.Map<Long, Totais> totaisAtivosPorVendas(List<Long> vendas) {
        var resultado = new java.util.HashMap<Long, Totais>();
        for (long venda : vendas) {
            var itens = listarAtivosPorVenda(venda);
            resultado.put(venda, new Totais(
                    itens.stream().map(VendaItem::getQuantidade).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add),
                    itens.stream().map(VendaItem::getSubtotal).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)));
        }
        return resultado;
    }

    void remover(VendaItem item);

    /** Sincroniza alterações pendentes antes de uma leitura JDBC na mesma transação. */
    default void flush() {}
}
