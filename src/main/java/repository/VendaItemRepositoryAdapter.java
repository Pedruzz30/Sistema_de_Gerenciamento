package repository;

import model.StatusVendaItem;
import model.VendaItem;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Repository
public class VendaItemRepositoryAdapter
        implements VendaItemRepository {

    private final JpaVendaItemRepository delegate;

    public VendaItemRepositoryAdapter(JpaVendaItemRepository delegate) {
        this.delegate = Objects.requireNonNull(
                delegate, "Repositorio JPA de item da venda e obrigatorio.");
    }

    @Override
    public VendaItem salvar(VendaItem item) {
        if (item == null) {
            throw new IllegalArgumentException(
                    "Item da venda e obrigatorio.");
        }

        return delegate.save(item);
    }

    @Override
    public Optional<VendaItem> buscarPorId(long id) {
        return delegate.findById(id);
    }

    @Override
    public List<VendaItem> listarPorVenda(long vendaId) {
        return delegate.findByVendaIdOrderByIdAsc(vendaId);
    }

    @Override
    public List<VendaItem> listarAtivosPorVenda(long vendaId) {
        return delegate.findByVendaIdAndStatusOrderByIdAsc(
                vendaId, StatusVendaItem.ATIVO);
    }

    @Override
    public java.util.Map<Long, Totais> totaisAtivosPorVendas(List<Long> vendas) {
        var resultado = new java.util.HashMap<Long, Totais>();
        // Limita o tamanho de IN mesmo no pior caso de cartoes numerados.
        for (int inicio = 0; inicio < vendas.size(); inicio += 500) {
            var lote = vendas.subList(inicio, Math.min(vendas.size(), inicio + 500));
            for (var linha : delegate.sumarizarPorVendas(lote, StatusVendaItem.ATIVO)) {
                resultado.put(linha.getVendaId(), new Totais(linha.getQuantidade(), linha.getTotal()));
            }
        }
        return resultado;
    }

    @Override
    public void flush() {
        delegate.flush();
    }

    @Override
    public void remover(VendaItem item) {
        if (item == null) {
            throw new IllegalArgumentException(
                    "Item da venda e obrigatorio.");
        }

        delegate.delete(item);
    }
}
