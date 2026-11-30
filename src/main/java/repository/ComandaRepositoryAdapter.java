package repository;

import model.Comanda;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ComandaRepositoryAdapter implements ComandaRepository {

    private final JpaComandaRepository delegate;

    public ComandaRepositoryAdapter(JpaComandaRepository delegate) {
        this.delegate = delegate;
    }

    @Override
public Comanda salvar(Comanda comanda) {
    if (comanda == null) {
        throw new IllegalArgumentException("Comanda e obrigatoria.");
    }

    // Forca a verificacao da restricao de unicidade no banco
    // antes de retornar ao servico.
    return delegate.saveAndFlush(comanda);
}

    @Override
    public Optional<Comanda> buscarAbertaPorNumero(int numero) {
        return delegate.findFirstByNumeroAndStatus(numero, Comanda.Status.ABERTA);
    }

    @Override
    public Optional<Comanda> buscarPorVendaId(long vendaId) {
        return delegate.findFirstByVendaId(vendaId);
    }

    @Override
    public List<Comanda> listarAbertas() {
        return delegate.findByStatusOrderByNumeroAsc(Comanda.Status.ABERTA);
    }

    @Override
    public PaginaHistorico listarHistorico(long filialId, java.time.LocalDateTime inicio, java.time.LocalDateTime fim,
                                          Integer numero, Comanda.Status status, int pagina, int tamanho) {
        // Consulta paginada em lote, sem buscar uma venda por linha.
        var resultado = delegate.buscarHistorico(filialId, inicio, fim, numero, status, Comanda.Status.ABERTA,
                        org.springframework.data.domain.PageRequest.of(pagina, tamanho));
        return new PaginaHistorico(resultado.getContent().stream().map(l -> new Historico(l.getVendaId(), l.getNumero(), l.getCliente(), l.getStatus(),
                        l.getAbertaEm(), l.getFechadaEm(), l.getAbertaPor(), l.getStatusVenda(),
                        l.getFinalizadaPor(), l.getCanceladaPor(), l.getValorTotal())).toList(), resultado.hasNext());
    }

    @Override
    public long contarFechadasEntre(java.time.LocalDateTime inicio, java.time.LocalDateTime fim) {
        return delegate.countByStatusAndFechadaEmGreaterThanEqualAndFechadaEmLessThan(Comanda.Status.FECHADA, inicio, fim);
    }
}
