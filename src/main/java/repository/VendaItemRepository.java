package repository;

import model.VendaItem;

import java.util.List;
import java.util.Optional;

public interface VendaItemRepository {

    VendaItem salvar(VendaItem item);

    Optional<VendaItem> buscarPorId(long id);

    List<VendaItem> listarPorVenda(long vendaId);

    List<VendaItem> listarAtivosPorVenda(long vendaId);

    void remover(VendaItem item);

    /** Sincroniza alterações pendentes antes de uma leitura JDBC na mesma transação. */
    default void flush() {}
}
