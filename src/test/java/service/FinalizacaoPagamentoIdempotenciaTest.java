package service;

import model.FormaPagamento;
import model.Venda;
import model.Usuario;
import model.Permissao;
import model.RegistroIdempotencia;
import repository.VendaRepository;
import repository.VendaItemRepository;
import repository.RegistroIdempotenciaRepository;
import java.util.Optional;
import model.VendaPagamento;
import org.junit.jupiter.api.Test;
import repository.VendaPagamentoRepository;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FinalizacaoPagamentoIdempotenciaTest {
    private static IntegracaoCaixaLegadoService.PagamentoInput pagamento(FormaPagamento forma, String valor, String recebido, String nsu) {
        return new IntegracaoCaixaLegadoService.PagamentoInput(forma, new BigDecimal(valor),
                recebido == null ? null : new BigDecimal(recebido), nsu);
    }

    @Test
    void assinaturaIncluiFormaValorRecebidoNsuEContexto() {
        var original = pagamento(FormaPagamento.DINHEIRO, "34.00", "50.00", null);
        String hash = FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7", List.of(original));
        assertEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7",
                List.of(pagamento(FormaPagamento.DINHEIRO, "34", "50.0", null))));
        assertNotEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7",
                List.of(pagamento(FormaPagamento.PIX, "34", null, null))));
        assertNotEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7",
                List.of(pagamento(FormaPagamento.DINHEIRO, "34", "100", null))));
        assertNotEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7",
                List.of(pagamento(FormaPagamento.DINHEIRO, "33", "50", null))));
        assertNotEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7",
                List.of(pagamento(FormaPagamento.DINHEIRO, "34", "50", "A:|B"))));
        assertNotEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=8", List.of(original)));
        assertNotEquals(hash, FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7", null));
        assertEquals(FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7", null),
                FinalizacaoVendaService.hashFinalizacaoComPagamentos("venda=7", List.of()));
    }

    @Test
    void legadoExigeEvidenciaDePagamentoEquivalente() {
        Venda venda = mock(Venda.class);
        when(venda.getId()).thenReturn(7L);
        when(venda.getValorTotal()).thenReturn(new BigDecimal("34.0000"));
        var repo = mock(VendaPagamentoRepository.class);
        var servico = new IntegracaoCaixaLegadoService(mock(CaixaService.class), repo);
        var dinheiro = pagamento(FormaPagamento.DINHEIRO, "14", "20", null);
        var pix = pagamento(FormaPagamento.PIX, "20", null, "ABC");
        when(repo.listarPorVenda(7L)).thenReturn(List.of(
                new VendaPagamento(venda, pix.forma(), pix.valor(), pix.valorRecebido(), pix.nsu()),
                new VendaPagamento(venda, dinheiro.forma(), dinheiro.valor(), dinheiro.valorRecebido(), dinheiro.nsu())));
        assertTrue(servico.pagamentosCorrespondemAoRegistrado(venda, List.of(dinheiro, pix)));
        assertFalse(servico.pagamentosCorrespondemAoRegistrado(venda, List.of(
                pagamento(FormaPagamento.DINHEIRO, "34", "50", null))));
        assertFalse(servico.pagamentosCorrespondemAoRegistrado(venda, List.of(
                pagamento(FormaPagamento.DINHEIRO, "14", "50", null), pix)));
        assertFalse(servico.pagamentosCorrespondemAoRegistrado(venda, List.of(
                dinheiro, pagamento(FormaPagamento.PIX, "20", null, "OUTRO"))));
        assertFalse(servico.pagamentosCorrespondemAoRegistrado(venda, null));
        when(repo.listarPorVenda(7L)).thenReturn(List.of());
        assertFalse(servico.pagamentosCorrespondemAoRegistrado(venda, List.of(dinheiro, pix)));
    }

    @Test
    void replayDoServicoRecusaMudancaFinanceiraSemExecutarNovaVenda() {
        var vendas = mock(VendaRepository.class);
        var itens = mock(VendaItemRepository.class);
        var registros = mock(RegistroIdempotenciaRepository.class);
        var integracao = mock(IntegracaoCaixaLegadoService.class);
        var venda = mock(Venda.class);
        var usuario = mock(Usuario.class, RETURNS_DEEP_STUBS);
        when(usuario.getClasse().possuiPermissao(Permissao.VER_VENDAS)).thenReturn(true);
        when(venda.getId()).thenReturn(7L);
        when(venda.getFilialId()).thenReturn(1L);
        when(vendas.buscarPorIdComLock(7L)).thenReturn(Optional.of(venda));
        when(vendas.buscarPorId(7L)).thenReturn(Optional.of(venda));
        when(itens.listarAtivosPorVenda(7L)).thenReturn(List.of());
        var original = List.of(pagamento(FormaPagamento.DINHEIRO, "34", "50", null));
        var alterado = List.of(pagamento(FormaPagamento.PIX, "34", null, null));
        String hash = FinalizacaoVendaService.hashFinalizacaoComPagamentos(
                "operacao=FINALIZAR_VENDA|venda=7|filial=1|caixa=1", original);
        when(registros.buscar(1L, "FINALIZAR_VENDA", "chave"))
                .thenReturn(Optional.of(new RegistroIdempotencia(1L, 1L, "FINALIZAR_VENDA", "chave", hash, 7L)));
        var servico = new FinalizacaoVendaService(vendas, itens, null, null, null, registros,
                null, null, null, null, integracao, null);

        assertSame(venda, servico.finalizar(usuario, 7L, "chave", 1, original));
        assertThrows(ConflitoIdempotenciaException.class,
                () -> servico.finalizar(usuario, 7L, "chave", 1, alterado));
        verify(registros, never()).salvarEFlush(any());
        verifyNoInteractions(integracao);
    }
}
