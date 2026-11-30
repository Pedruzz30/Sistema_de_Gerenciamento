package repository;

import model.Comanda;

import java.util.List;
import java.util.Optional;

public interface ComandaRepository {
    Comanda salvar(Comanda comanda);
    Optional<Comanda> buscarAbertaPorNumero(int numero);
    Optional<Comanda> buscarPorVendaId(long vendaId);
    List<Comanda> listarAbertas();
    record Historico(long vendaId, int numero, String cliente, Comanda.Status status,
                     java.time.LocalDateTime abertaEm, java.time.LocalDateTime fechadaEm,
                     Long abertaPor, model.StatusVenda statusVenda, Long finalizadaPor, Long canceladaPor,
                     java.math.BigDecimal valorTotal) {}
    record PaginaHistorico(List<Historico> registros, boolean temProxima) {}
    default PaginaHistorico listarHistorico(long filialId, java.time.LocalDateTime inicio, java.time.LocalDateTime fim,
                                           Integer numero, Comanda.Status status, int pagina, int tamanho) {
        throw new UnsupportedOperationException("Historico de comandas indisponivel.");
    }
    long contarFechadasEntre(java.time.LocalDateTime inicio, java.time.LocalDateTime fim);
}
