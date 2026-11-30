package integration;

import app.Main;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import model.Usuario;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import repository.UsuarioRepository;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fluxo de balcão no banco real: cadastrar a bebida, bipar, vender dividindo
 * entre Pix e dinheiro, conferir estoque e gaveta, e cancelar.
 */
@SpringBootTest(
        classes = Main.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.port=0"
)
class PdvBalcaoApiIntegrationTest {

    private static final AtomicInteger SEQUENCIA = new AtomicInteger();

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UsuarioRepository usuarioRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private service.FinalizacaoVendaService finalizacaoVendaService;

    private Usuario gerente;
    private Usuario caixa;

    @BeforeEach
    void setUp() {
        gerente = usuarioRepository.listarTodos().stream()
                .filter(usuario -> "52998224725".equals(usuario.getCpfBruto()))
                .findFirst()
                .orElseThrow();
        caixa = usuarioRepository.listarTodos().stream()
                .filter(usuario -> "93541134780".equals(usuario.getCpfBruto()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void cadastrarBiparVenderDividindoPagamentoECancelar() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "1");
        String eanFardo = ean13(sufixo + "2");
        int numeroCaixa = numeroCaixaUnico();

        // Cadastro rápido
        JsonNode cadastro = json(assertOk(post("/api/produtos/revenda", revenda(
                "Cerveja teste " + sufixo, eanLata, eanFardo), gerente)));
        int produtoId = cadastro.path("produtoId").asInt();
        assertEquals(24, cadastro.path("quantidadeAtual").asInt());
        assertEquals(3, cadastro.path("variacoes").size());
        assertEquals(3, cadastro.path("codigos").size());

        // Bipe: a operadora de caixa lê o código
        JsonNode leitura = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa)));
        assertEquals("EAN13", leitura.path("tipo").asText());
        assertEquals("Gelada", leitura.path("variacao").path("variacaoNome").asText());
        assertEquals(1, leitura.path("alternativas").size());
        assertEquals("Natural", leitura.path("alternativas").get(0).path("variacaoNome").asText());
        long gelada = leitura.path("variacao").path("variacaoId").asLong();
        long natural = leitura.path("alternativas").get(0).path("variacaoId").asLong();
        long fardo = json(assertOk(get("/api/pdv/codigos/" + eanFardo, caixa))).path("variacao").path("variacaoId").asLong();

        assertEquals(HttpStatus.NOT_FOUND, get("/api/pdv/codigos/" + ean13(sufixo + "9"), caixa).getStatusCode());

        // A lista inteira, usada como cache na abertura do PDV, traz os códigos
        JsonNode lista = json(assertOk(get("/api/pdv/codigos", caixa)));
        assertTrue(contemCodigo(lista, eanLata));

        // A tela do PDV consulta a configuração antes de lançar o item
        JsonNode configuracao = json(assertOk(get(
                "/api/cardapio/variacoes/" + gelada + "/configuracao?filialId=1&canal=BALCAO", caixa)));
        assertEquals(0, configuracao.path("grupos").size());

        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 50), caixa));

        // 2 geladas (10,00) + 1 natural (4,00) + 1 fardo de 12 (40,00) = 54,00
        JsonNode venda = json(assertOk(post("/api/vendas", Map.of("filialId", 1, "canal", "BALCAO", "itens", List.of(
                Map.of("variacaoId", gelada, "quantidade", "2"),
                Map.of("variacaoId", natural, "quantidade", "1"),
                Map.of("variacaoId", fardo, "quantidade", "1")
        )), caixa)));
        long vendaId = venda.path("id").asLong();

        // Soma diferente do total é recusada
        ResponseEntity<String> divergente = postIdempotente("/api/vendas/" + vendaId + "/finalizar", Map.of(
                "numeroCaixaLegado", numeroCaixa,
                "pagamentos", List.of(Map.of("forma", "PIX", "valor", "10.00"))
        ), caixa, "pag-divergente-" + sufixo);
        assertEquals(HttpStatus.BAD_REQUEST, divergente.getStatusCode(), divergente.getBody());
        assertEquals(24, quantidadeNaTelaDeEstoque(produtoId), "Falha no pagamento nao pode baixar estoque");

        // R$ 30 no Pix + R$ 24 em dinheiro (recebeu R$ 30, troco de R$ 6)
        Map<String, Object> dinheiro = new LinkedHashMap<>();
        dinheiro.put("forma", "DINHEIRO");
        dinheiro.put("valor", "24.00");
        dinheiro.put("valorRecebido", "30.00");
        assertOk(postIdempotente("/api/vendas/" + vendaId + "/finalizar", Map.of(
                "numeroCaixaLegado", numeroCaixa,
                "pagamentos", List.of(Map.of("forma", "PIX", "valor", "30.00"), dinheiro)
        ), caixa, "pag-ok-" + sufixo));

        // Estoque: 24 - 2 - 1 - 12 = 9, no saldo oficial e na tela de Estoque
        assertEquals(9, quantidadeNaTelaDeEstoque(produtoId));
        assertBig("9", json(assertOk(get("/api/produtos/" + produtoId + "/estoque", gerente))).path("quantidadeAtual").decimalValue());

        // Gaveta: 50 + 24 (o Pix não passa por ela)
        JsonNode sessao = caixaAberto(numeroCaixa);
        assertBig("74", sessao.path("dinheiroNaGaveta").decimalValue());
        assertBig("54", sessao.path("totalVendas").decimalValue());
        assertBig("30", sessao.path("vendasPorForma").path("PIX").decimalValue());
        assertBig("24", sessao.path("vendasPorForma").path("DINHEIRO").decimalValue());
        assertEquals(1, sessao.path("quantidadeVendas").asInt());

        JsonNode movimentos = json(assertOk(get("/api/caixas/sessoes/" + sessao.path("caixaId").asLong() + "/movimentacoes", caixa)));
        assertEquals(2, movimentos.size());
        assertTrue(movimentos.get(0).path("id").asLong() > 0, "ID gerado pelo banco");
        assertTrue(movimentos.get(0).path("id").asLong() != movimentos.get(1).path("id").asLong());

        // Cancelamento: ESTORNO_VENDA nas formas pagas, nunca SANGRIA
        assertOk(postIdempotente("/api/vendas/" + vendaId + "/cancelar",
                Map.of("motivo", "Cliente desistiu"), gerente, "cancelar-" + sufixo));
        assertEquals(24, quantidadeNaTelaDeEstoque(produtoId));
        JsonNode depois = caixaAberto(numeroCaixa);
        assertBig("50", depois.path("dinheiroNaGaveta").decimalValue());
        assertBig("0", depois.path("totalVendas").decimalValue());
        JsonNode movimentosDepois = json(assertOk(get("/api/caixas/sessoes/" + depois.path("caixaId").asLong() + "/movimentacoes", caixa)));
        boolean temEstorno = false;
        for (JsonNode movimento : movimentosDepois) {
            assertFalse("SANGRIA".equals(movimento.path("tipo").asText()));
            temEstorno |= "ESTORNO_VENDA".equals(movimento.path("tipo").asText());
        }
        assertTrue(temEstorno);
    }

    @Test
    void sangriaESuprimentoAbaixoDeMeioCentavoNaoAlteramCaixa() throws Exception {
        int numero = numeroCaixaUnico();
        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numero, "saldoInicial", 10), gerente));
        for (String rota : List.of("sangria", "suprimento")) {
            var resposta = post("/api/caixas/" + rota,
                    Map.of("numeroCaixa", numero, "valor", "0.004"), gerente);
            assertEquals(HttpStatus.BAD_REQUEST, resposta.getStatusCode());
            assertEquals("Valor deve ser maior que zero.", json(resposta).path("erro").asText());
        }
        var sessao = caixaAberto(numero);
        assertBig("10.00", sessao.path("dinheiroNaGaveta").decimalValue());
        assertEquals(0L, jdbc.queryForObject(
                "select count(*) from movimentacoes_caixa where caixa_id = ?",
                Long.class, sessao.path("caixaId").asLong()));

        assertOk(post("/api/caixas/suprimento", Map.of("numeroCaixa", numero, "valor", "0.005"), gerente));
        assertBig("10.01", caixaAberto(numero).path("dinheiroNaGaveta").decimalValue());
    }

    @Test
    void operadoraDeCaixaNaoCadastraMasFazSangriaComAutorizacaoDoGerente() throws Exception {
        String sufixo = sufixoUnico();
        int numeroCaixa = numeroCaixaUnico();

        assertEquals(HttpStatus.FORBIDDEN,
                post("/api/produtos/revenda", revenda("Proibido " + sufixo, "", ""), caixa).getStatusCode());

        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 100), caixa));

        assertEquals(HttpStatus.FORBIDDEN, post("/api/caixas/sangria",
                Map.of("numeroCaixa", numeroCaixa, "valor", 40, "descricao", "Cofre"), caixa).getStatusCode());

        assertEquals(HttpStatus.FORBIDDEN, post("/api/caixas/sangria", Map.of(
                "numeroCaixa", numeroCaixa, "valor", 40, "descricao", "Cofre",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "errada")
        ), caixa).getStatusCode());

        assertOk(post("/api/caixas/sangria", Map.of(
                "numeroCaixa", numeroCaixa, "valor", 40, "descricao", "Cofre",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")
        ), caixa));
        assertBig("60", caixaAberto(numeroCaixa).path("dinheiroNaGaveta").decimalValue());

        // Venda só com valor, sem itens, não baixa estoque: exige gerente.
        assertEquals(HttpStatus.FORBIDDEN, post("/api/caixas/venda",
                Map.of("numeroCaixa", numeroCaixa, "valor", 10, "descricao", "Avulsa"), caixa).getStatusCode());

        // Encerramento: compara só o dinheiro contado.
        JsonNode fechamento = json(assertOk(post("/api/caixas/encerrar", Map.of(
                "numeroCaixa", numeroCaixa, "valorContado", "55.00", "observacao", "", "deixarComandasAbertas", true,
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")
        ), caixa)));
        assertBig("-5", fechamento.path("divergencia").decimalValue());
    }

    @Test
    void transferirParteDeUmItemEJuntarComandas() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "1");
        int origem = numerosDeComandaLivres(1000, 8999, 2);
        int destino = origem + 1;
        json(assertOk(post("/api/produtos/revenda", revenda("Transferir " + sufixo, eanLata, ""), gerente)));
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();

        long vendaOrigem = json(assertOk(post("/api/comandas/" + origem + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        long item = json(assertOk(post("/api/vendas/" + vendaOrigem + "/itens", Map.of("variacaoId", gelada, "quantidade", "3"), caixa))).path("id").asLong();

        // Pedidos inválidos não podem criar o destino nem alterar a origem.
        for (var itensInvalidos : List.of(
                List.of(Map.of("itemId", item, "quantidade", "1"), Map.of("itemId", item, "quantidade", "1")),
                List.of(Map.of("itemId", item, "quantidade", "0.0000001")),
                List.of(Map.of("itemId", item, "quantidade", "1"), Map.of("itemId", 0L, "quantidade", "0")))) {
            assertTrue(post("/api/comandas/" + destino + "/transferir",
                    Map.of("vendaOrigemId", vendaOrigem, "itens", itensInvalidos), caixa)
                    .getStatusCode().is4xxClientError(), "Pedido invalido deve ser recusado integralmente");
            assertBig("15", totalComanda(origem));
            assertEquals(null, totalComanda(destino));
        }

        // Um terminal que observou um cartao antigo nao pode transferir para o novo cliente.
        long destinoAntigo = json(assertOk(post("/api/comandas/" + destino + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        assertOk(delete("/api/comandas/" + destino, caixa));
        assertEquals(0L, json(assertOk(get("/api/comandas/" + destino + "/identidade", caixa))).path("vendaId").asLong());
        long destinoNovo = json(assertOk(post("/api/comandas/" + destino + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        assertTrue(destinoNovo != destinoAntigo);
        assertEquals(destinoNovo, json(assertOk(get("/api/comandas/" + destino + "/identidade", caixa))).path("vendaId").asLong());
        for (long esperado : new long[]{destinoAntigo, 0L}) {
            assertTrue(postIdempotente("/api/comandas/" + destino + "/transferir", Map.of(
                    "vendaOrigemId", vendaOrigem, "vendaDestinoEsperada", esperado,
                    "itens", List.of(Map.of("itemId", item, "quantidade", "1"))), caixa,
                    "destino-antigo-" + vendaOrigem + "-" + esperado).getStatusCode().is4xxClientError());
            assertBig("15", totalComanda(origem));
            assertBig("0", totalComanda(destino));
        }

        // O catalogo mudou depois do consumo: fracionar nao reprecifica o pedido.
        jdbc.update("update variacoes_item_cardapio set preco_venda = 9 where id = ?", gelada);
        // Uma das 3 latas foi para a mesa do lado.
        String rotaParcial = "/api/comandas/" + destino + "/transferir";
        var corpoParcial = Map.of("vendaOrigemId", vendaOrigem, "vendaDestinoEsperada", destinoNovo,
                "itens", List.of(Map.of("itemId", item, "quantidade", "1")));
        String chaveParcial = "comanda-transferir-parte-" + vendaOrigem;
        JsonNode parte = json(assertOk(postIdempotente(rotaParcial, corpoParcial, caixa, chaveParcial)));
        assertEquals(parte, json(assertOk(postIdempotente(rotaParcial, corpoParcial, caixa, chaveParcial))),
                "Mesmo recibo sem mover outra lata");
        var recuperar = Map.of("tipo", "transferir", "vendaOrigemId", vendaOrigem);
        String rotaRecuperar = "/api/comandas/recuperar-operacao";
        assertTrue(json(assertOk(postIdempotente(rotaRecuperar, recuperar, caixa, chaveParcial))).path("executada").asBoolean());
        assertTrue(postIdempotente(rotaRecuperar, recuperar, gerente, chaveParcial).getStatusCode().is4xxClientError());
        String chaveAtrasada = chaveParcial + "-atrasada";
        assertTrue(json(assertOk(postIdempotente(rotaRecuperar, recuperar, caixa, chaveAtrasada))).path("cancelada").asBoolean());
        assertTrue(postIdempotente(rotaParcial, corpoParcial, caixa, chaveAtrasada).getStatusCode().is4xxClientError());
        assertTrue(json(assertOk(postIdempotente(rotaRecuperar, recuperar, caixa, chaveAtrasada))).path("cancelada").asBoolean());
        assertEquals(1, parte.path("itensMovidos").asInt());
        assertFalse(parte.path("origemVazia").asBoolean());
        assertBig("10", totalComanda(origem));
        assertBig("5", totalComanda(destino));

        assertTrue(post("/api/comandas/" + destino + "/transferir", Map.of(
                "vendaOrigemId", vendaOrigem, "itens", List.of(Map.of("itemId", item, "quantidade", "5"))), caixa)
                .getStatusCode().is4xxClientError(), "Mais do que tem é recusado");
        assertTrue(post("/api/comandas/" + origem + "/transferir", Map.of(
                "vendaOrigemId", vendaOrigem, "itens", List.of(Map.of("itemId", item, "quantidade", "1"))), caixa)
                .getStatusCode().is4xxClientError(), "Para a própria comanda é recusado");

        // Juntar: o resto vai inteiro e a comanda de origem fecha. Reenvio devolve o recibo original.
        String rota = "/api/comandas/" + destino + "/transferir";
        var corpo = Map.of("vendaOrigemId", vendaOrigem, "itens", List.of(Map.of("itemId", item, "quantidade", "2")));
        String chave = "comanda-transferir-" + vendaOrigem;
        JsonNode juntar = json(assertOk(postIdempotente(rota, corpo, caixa, chave)));
        assertEquals(juntar, json(assertOk(postIdempotente(rota, corpo, caixa, chave))));
        assertTrue(postIdempotente(rota, Map.of("vendaOrigemId", vendaOrigem, "itens",
                List.of(Map.of("itemId", item, "quantidade", "1"))), caixa, chave).getStatusCode().is4xxClientError());
        assertTrue(juntar.path("origemVazia").asBoolean());
        assertEquals(origem, juntar.path("comandaOrigemFechada").asInt());
        assertBig("15", totalComanda(destino));
        assertEquals(null, totalComanda(origem), "A comanda juntada sai da lista");
        assertVendaDeComandaEncerrada(vendaOrigem, gelada);
    }

    @Test
    void tirarItemDaComandaPedeGerenteEMotivo() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "2");
        int numero = numerosDeComandaLivres(9000, 9899, 1);
        json(assertOk(post("/api/produtos/revenda", revenda("Retirar " + sufixo, eanLata, ""), gerente)));
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();
        long venda = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        long item = json(assertOk(post("/api/vendas/" + venda + "/itens", Map.of("variacaoId", gelada, "quantidade", "3"), caixa))).path("id").asLong();

        // Pela rota comum da venda, a operadora não tira nem diminui item de comanda.
        assertEquals(HttpStatus.FORBIDDEN, delete("/api/vendas/" + venda + "/itens/" + item, caixa).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, put("/api/vendas/" + venda + "/itens/" + item,
                Map.of("variacaoId", gelada, "quantidade", "1"), caixa).getStatusCode());

        Map<String, Object> gerenteOk = Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234");
        List<Map<String, Object>> umaLata = List.of(Map.of("itemId", item, "quantidade", "1"));
        assertEquals(HttpStatus.FORBIDDEN, post("/api/comandas/" + numero + "/retirar",
                Map.of("itens", umaLata, "motivo", "Lançado errado"), caixa).getStatusCode(), "Sem o gerente");
        assertEquals(HttpStatus.FORBIDDEN, post("/api/comandas/" + numero + "/retirar", Map.of("itens", umaLata, "motivo", "Lançado errado",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "errada")), caixa).getStatusCode(), "Senha errada");
        assertTrue(post("/api/comandas/" + numero + "/retirar", Map.of("itens", umaLata, "motivo", " ", "autorizacao", gerenteOk), caixa)
                .getStatusCode().is4xxClientError(), "Sem motivo");
        assertTrue(post("/api/comandas/" + numero + "/retirar", Map.of("itens", List.of(Map.of("itemId", item, "quantidade", "4")),
                "motivo", "Lançado errado", "autorizacao", gerenteOk), caixa).getStatusCode().is4xxClientError(), "Mais do que tem");

        for (var itensInvalidos : List.of(
                List.of(Map.of("itemId", item, "quantidade", "1"), Map.of("itemId", item, "quantidade", "1")),
                List.of(Map.of("itemId", item, "quantidade", "0.0000001")),
                List.of(Map.of("itemId", item, "quantidade", "1"), Map.of("itemId", 0L, "quantidade", "-1")))) {
            assertTrue(post("/api/comandas/" + numero + "/retirar",
                    Map.of("itens", itensInvalidos, "motivo", "Lancado errado"), gerente)
                    .getStatusCode().is4xxClientError(), "Pedido invalido deve ser recusado integralmente");
            assertBig("15", totalComanda(numero));
        }

        // A retirada parcial tambem preserva o preco contratado.
        jdbc.update("update variacoes_item_cardapio set preco_venda = 9 where id = ?", gelada);
        // Com o gerente: 1 das 3 latas sai.
        String rotaParcial = "/api/comandas/" + numero + "/retirar";
        var corpoParcial = Map.of("vendaOrigemId", venda, "itens", umaLata, "motivo", "Lançado errado", "autorizacao", gerenteOk);
        String chaveParcial = "comanda-retirar-parte-" + venda;
        JsonNode retirada = json(assertOk(postIdempotente(rotaParcial, corpoParcial, caixa, chaveParcial)));
        assertEquals(retirada, json(assertOk(postIdempotente(rotaParcial, corpoParcial, caixa, chaveParcial))),
                "Mesmo recibo sem retirar outra lata");
        assertTrue(json(assertOk(postIdempotente("/api/comandas/recuperar-operacao",
                Map.of("tipo", "retirar", "vendaOrigemId", venda), caixa, chaveParcial))).path("executada").asBoolean(),
                "Operador consulta apenas a conclusao, sem repetir a retirada nem a senha");
        assertTrue(postIdempotente(rotaParcial, Map.of("vendaOrigemId", venda, "itens", umaLata,
                "motivo", "Motivo diferente", "autorizacao", gerenteOk), caixa, chaveParcial).getStatusCode().is4xxClientError());
        assertBig("5", retirada.path("valor").decimalValue());
        assertFalse(retirada.path("comandaFechada").asBoolean());
        assertBig("10", totalComanda(numero));
        assertTrue(postIdempotente(rotaParcial, Map.of("vendaOrigemId", venda,
                "itens", List.of(Map.of("itemId", item, "quantidade", "1", "quantidadeEsperada", "3")),
                "motivo", "Lançado errado", "autorizacao", gerenteOk), caixa,
                chaveParcial + "-desatualizada").getStatusCode().is4xxClientError());
        assertBig("10", totalComanda(numero));

        // O gerente no caixa tira o resto sem pedir senha; vazia, a comanda fecha.
        String rota = "/api/comandas/" + numero + "/retirar";
        var corpo = Map.of("vendaOrigemId", venda, "itens", List.of(Map.of("itemId", item, "quantidade", "2")),
                "motivo", "Cliente desistiu");
        String chave = "comanda-retirar-" + venda;
        JsonNode resto = json(assertOk(postIdempotente(rota, corpo, gerente, chave)));
        assertEquals(resto, json(assertOk(postIdempotente(rota, corpo, gerente, chave))));
        assertTrue(postIdempotente(rota, corpo, caixa, chave).getStatusCode().is4xxClientError(),
                "Reenvio nao dispensa autorizacao");
        long nova = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), gerente))).path("vendaId").asLong();
        assertTrue(nova != venda);
        assertEquals(resto, json(assertOk(postIdempotente(rota, corpo, gerente, chave))));
        assertTrue(postIdempotente(rota, corpo, gerente, chave + "-nova").getStatusCode().is4xxClientError());
        assertBig("0", totalComanda(numero));
        assertOk(delete("/api/comandas/" + numero, gerente));
        assertTrue(resto.path("comandaFechada").asBoolean());
        assertEquals(null, totalComanda(numero), "A comanda vazia sai da lista");
        assertVendaDeComandaEncerrada(venda, gelada);
    }

    @Test
    void recuperacaoPagamentoImpedeChegadaTardiaEConfirmaRecibo() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "6");
        int numeroCaixa = numeroCaixaUnico();
        assertOk(post("/api/produtos/revenda", revenda("Recuperar pagamento " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 50), caixa));
        long venda = json(assertOk(post("/api/vendas", Map.of("filialId", 1, "canal", "BALCAO", "itens",
                List.of(Map.of("variacaoId", variacao, "quantidade", "1"))), caixa))).path("id").asLong();
        String finalizar = "/api/vendas/" + venda + "/finalizar";
        String recuperar = "/api/vendas/" + venda + "/recuperar-pagamento";
        var corpo = Map.of("numeroCaixaLegado", numeroCaixa, "pagamentos", List.of(Map.of("forma", "PIX", "valor", "5")));
        String atrasada = "pag-recuperar-" + venda;
        JsonNode cancelada = json(assertOk(postIdempotente(recuperar, Map.of(), caixa, atrasada)));
        assertTrue(cancelada.path("cancelada").asBoolean());
        assertTrue(postIdempotente(finalizar, corpo, caixa, atrasada).getStatusCode().is4xxClientError());
        assertEquals("RASCUNHO", json(assertOk(get("/api/vendas/" + venda, caixa))).path("status").asText());
        assertBig("0", caixaAberto(numeroCaixa).path("totalVendas").decimalValue());

        String efetiva = atrasada + "-efetiva";
        assertOk(postIdempotente(finalizar, corpo, caixa, efetiva));
        JsonNode confirmada = json(assertOk(postIdempotente(recuperar, Map.of(), caixa, efetiva)));
        assertTrue(confirmada.path("executada").asBoolean());
        assertFalse(confirmada.path("cancelada").asBoolean());
        assertEquals(confirmada, json(assertOk(postIdempotente(recuperar, Map.of(), caixa, efetiva))));
        assertTrue(postIdempotente(recuperar, Map.of(), gerente, efetiva).getStatusCode().is4xxClientError());
        assertBig("5", caixaAberto(numeroCaixa).path("totalVendas").decimalValue());
    }

    @Test
    void transferenciaConcorrenteComMesmaChaveExecutaUmaVez() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "8");
        int origem = numerosDeComandaLivres(1000, 8999, 2);
        int destino = origem + 1;
        assertOk(post("/api/produtos/revenda", revenda("Replay concorrente " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        long venda = json(assertOk(post("/api/comandas/" + origem + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        long item = json(assertOk(post("/api/vendas/" + venda + "/itens",
                Map.of("variacaoId", variacao, "quantidade", "3"), caixa))).path("id").asLong();
        long alvo = json(assertOk(post("/api/comandas/" + destino + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        String rota = "/api/comandas/" + destino + "/transferir";
        var corpo = Map.of("vendaOrigemId", venda, "vendaDestinoEsperada", alvo,
                "itens", List.of(Map.of("itemId", item, "quantidade", "1")));
        String chave = "comanda-concorrente-" + venda;
        var resultados = executarEmParalelo(
                () -> postIdempotente(rota, corpo, caixa, chave),
                () -> postIdempotente(rota, corpo, caixa, chave));
        assertTrue(resultados.stream().anyMatch(r -> r.getStatusCode().is2xxSuccessful()));
        assertTrue(resultados.stream().allMatch(r -> r.getStatusCode().is2xxSuccessful()
                || r.getStatusCode().is4xxClientError()));
        JsonNode recibo = json(assertOk(postIdempotente(rota, corpo, caixa, chave)));
        assertEquals(1, recibo.path("itensMovidos").asInt());
        assertBig("10", totalComanda(origem));
        assertBig("5", totalComanda(destino));

        // Chaves diferentes, mesma quantidade observada: apenas uma alteracao pode vencer.
        var observado = Map.of("vendaOrigemId", venda, "vendaDestinoEsperada", alvo,
                "itens", List.of(Map.of("itemId", item, "quantidade", "1", "quantidadeEsperada", "2")));
        var distintas = executarEmParalelo(
                () -> postIdempotente(rota, observado, caixa, chave + "-a"),
                () -> postIdempotente(rota, observado, gerente, chave + "-b"));
        assertEquals(1L, distintas.stream().filter(r -> r.getStatusCode().is2xxSuccessful()).count());
        assertEquals(1L, distintas.stream().filter(r -> r.getStatusCode().is4xxClientError()).count());
        assertBig("5", totalComanda(origem));
        assertBig("10", totalComanda(destino));

        // Corrida entre a mutacao atrasada e o cancelamento seguro da chave.
        String outraChave = chave + "-recuperar";
        var recuperar = Map.of("tipo", "transferir", "vendaOrigemId", venda);
        var disputa = executarEmParalelo(
                () -> postIdempotente(rota, corpo, caixa, outraChave),
                () -> postIdempotente("/api/comandas/recuperar-operacao", recuperar, caixa, outraChave));
        assertTrue(disputa.stream().allMatch(r -> r.getStatusCode().is2xxSuccessful()
                || r.getStatusCode().is4xxClientError()));
        JsonNode estado = json(assertOk(postIdempotente("/api/comandas/recuperar-operacao", recuperar, caixa, outraChave)));
        assertTrue(estado.path("executada").asBoolean() != estado.path("cancelada").asBoolean());
        if (estado.path("executada").asBoolean()) {
            assertEquals(null, totalComanda(origem));
            assertBig("15", totalComanda(destino));
        } else {
            assertBig("5", totalComanda(origem));
            assertBig("10", totalComanda(destino));
        }
    }

    private List<ResponseEntity<String>> executarEmParalelo(
            java.util.concurrent.Callable<ResponseEntity<String>> a,
            java.util.concurrent.Callable<ResponseEntity<String>> b) throws Exception {
        var prontos = new java.util.concurrent.CountDownLatch(2);
        var inicio = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var x = pool.submit(() -> {
                prontos.countDown();
                if (!inicio.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Inicio nao liberado");
                return a.call();
            });
            var y = pool.submit(() -> {
                prontos.countDown();
                if (!inicio.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Inicio nao liberado");
                return b.call();
            });
            assertTrue(prontos.await(10, java.util.concurrent.TimeUnit.SECONDS));
            inicio.countDown();
            return List.of(x.get(30, java.util.concurrent.TimeUnit.SECONDS), y.get(30, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            inicio.countDown();
            pool.shutdownNow();
        }
    }

    private void assertVendaDeComandaEncerrada(long venda, long variacao) throws Exception {
        JsonNode antiga = json(assertOk(get("/api/vendas/" + venda, caixa)));
        assertEquals("CANCELADA", antiga.path("status").asText());
        assertTrue(post("/api/vendas/" + venda + "/itens",
                Map.of("variacaoId", variacao, "quantidade", "1"), caixa).getStatusCode().is4xxClientError(),
                "Terminal desatualizado nao pode ressuscitar a venda de uma comanda encerrada");
        assertTrue(postIdempotente("/api/vendas/" + venda + "/finalizar", Map.of(), caixa,
                "comanda-encerrada-" + venda).getStatusCode().is4xxClientError(),
                "Encerrar rascunho nao cria venda financeira");
        assertEquals("CANCELADA", jdbc.queryForObject("select status from vendas where id = ?", String.class, venda));
        assertEquals(0L, jdbc.queryForObject("select count(*) from vendas where id = ? and finalizada_em is not null", Long.class, venda));
    }

    @Test
    void excluirComandaVaziaInvalidaVendaAntigaENaoAfetaReabertura() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "6");
        int numero = numerosDeComandaLivres(1000, 8999, 1);
        assertOk(post("/api/produtos/revenda", revenda("Comanda vazia " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        long antiga = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong();

        assertOk(delete("/api/comandas/" + numero, caixa));
        assertEquals(null, totalComanda(numero));
        assertVendaDeComandaEncerrada(antiga, variacao);

        long nova = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        assertTrue(nova != antiga, "Reutilizar cartao gera outra venda");
        String rota = "/api/comandas/" + numero;
        assertTrue(delete(rota + "?vendaEsperada=" + antiga, caixa).getStatusCode().is4xxClientError());
        assertTrue(post(rota + "/abrir", Map.of("cliente", "Nome antigo", "vendaEsperada", antiga), caixa).getStatusCode().is4xxClientError());
        assertTrue(post(rota + "/abrir", Map.of("cliente", "Outro cliente", "vendaEsperada", 0), caixa).getStatusCode().is4xxClientError());
        assertEquals(nova, json(assertOk(post(rota + "/abrir", Map.of("vendaEsperada", nova), caixa))).path("vendaId").asLong());
        assertTrue(put(rota + "/cliente", Map.of("cliente", "Nome antigo", "vendaEsperada", antiga), caixa).getStatusCode().is4xxClientError());
        assertTrue(post(rota + "/cozinha?vendaEsperada=" + antiga, Map.of(), caixa).getStatusCode().is4xxClientError());
        for (long esperada : new long[]{antiga, 0}) {
            assertTrue(post(rota + "/lancar", Map.of("vendaEsperada", esperada,
                    "itens", List.of(Map.of("variacaoId", variacao, "quantidade", "1"))), caixa).getStatusCode().is4xxClientError());
        }
        assertBig("0", totalComanda(numero));
        assertTrue(json(assertOk(get(rota, caixa))).path("cliente").isNull());
        assertOk(post("/api/vendas/" + nova + "/itens", Map.of("variacaoId", variacao, "quantidade", "1"), caixa));
        assertBig("5", totalComanda(numero));
        assertVendaDeComandaEncerrada(antiga, variacao);
    }

    @Test
    void aberturaEstritaConcorrenteNaoRetomaNemRenomeiaAtendimentoAlheio() throws Exception {
        int numero = numerosDeComandaLivres(1000, 8999, 1);
        String rota = "/api/comandas/" + numero;
        var respostas = executarEmParalelo(
                () -> post(rota + "/abrir", Map.of("cliente", "Primeiro", "vendaEsperada", 0), caixa),
                () -> post(rota + "/abrir", Map.of("cliente", "Segundo", "vendaEsperada", 0), gerente));
        assertEquals(1, respostas.stream().filter(r -> r.getStatusCode().is2xxSuccessful()).count());
        assertEquals(1, respostas.stream().filter(r -> r.getStatusCode().is4xxClientError()).count());
        JsonNode vencedora = json(respostas.stream().filter(r -> r.getStatusCode().is2xxSuccessful()).findFirst().orElseThrow());
        JsonNode atual = json(assertOk(get(rota, caixa)));
        assertEquals(vencedora.path("vendaId"), atual.path("vendaId"));
        assertEquals(vencedora.path("cliente"), atual.path("cliente"));
        long venda = atual.path("vendaId").asLong();
        assertOk(delete(rota + "?vendaEsperada=" + venda, caixa));
        assertTrue(post(rota + "/abrir", Map.of("vendaEsperada", venda), caixa).getStatusCode().is4xxClientError());
        assertTrue(get(rota, caixa).getStatusCode().is4xxClientError());
    }

    @Test
    void lancamentoConcorrenteComExclusaoVaziaNaoDeixaConsumoOrfao() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "7");
        int numero = numerosDeComandaLivres(1000, 8999, 1);
        assertOk(post("/api/produtos/revenda", revenda("Comanda concorrente " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        long venda = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        var prontos = new java.util.concurrent.CountDownLatch(2);
        var inicio = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var excluir = pool.submit(() -> {
                prontos.countDown();
                if (!inicio.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Inicio nao liberado");
                return delete("/api/comandas/" + numero, gerente);
            });
            var lancar = pool.submit(() -> {
                prontos.countDown();
                if (!inicio.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Inicio nao liberado");
                return post("/api/vendas/" + venda + "/itens", Map.of("variacaoId", variacao, "quantidade", "1"), caixa);
            });
            assertTrue(prontos.await(10, java.util.concurrent.TimeUnit.SECONDS));
            inicio.countDown();
            var exclusao = excluir.get(30, java.util.concurrent.TimeUnit.SECONDS);
            var lancamento = lancar.get(30, java.util.concurrent.TimeUnit.SECONDS);
            boolean excluida = exclusao.getStatusCode().is2xxSuccessful();
            boolean lancado = lancamento.getStatusCode().is2xxSuccessful();
            assertTrue(excluida != lancado, () -> exclusao.getStatusCode() + ": " + exclusao.getBody()
                    + " / " + lancamento.getStatusCode() + ": " + lancamento.getBody());
            if (excluida) {
                assertTrue(lancamento.getStatusCode().is4xxClientError());
                assertEquals(null, totalComanda(numero));
                assertVendaDeComandaEncerrada(venda, variacao);
            } else {
                assertTrue(exclusao.getStatusCode().is4xxClientError());
                assertBig("5", totalComanda(numero));
                assertEquals("RASCUNHO", jdbc.queryForObject("select status from vendas where id = ?", String.class, venda));
            }
        } finally {
            inicio.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void encerrarCaixaComComandaAbertaPedeConfirmacao() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "3");
        int numeroCaixa = numeroCaixaUnico();
        int numero = numerosDeComandaLivres(9000, 9899, 1);
        json(assertOk(post("/api/produtos/revenda", revenda("Aberta " + sufixo, eanLata, ""), gerente)));
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();
        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 0), gerente));
        long venda = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), gerente))).path("vendaId").asLong();
        assertOk(post("/api/vendas/" + venda + "/itens", Map.of("variacaoId", gelada, "quantidade", "1"), gerente));

        ResponseEntity<String> aviso = post("/api/caixas/encerrar",
                Map.of("numeroCaixa", numeroCaixa, "valorContado", "0", "observacao", ""), gerente);
        assertEquals(HttpStatus.CONFLICT, aviso.getStatusCode());
        boolean listada = false;
        for (JsonNode c : json(aviso).path("comandasAbertas")) listada |= c.path("numero").asInt() == numero;
        assertTrue(listada, "O aviso lista a comanda aberta");
        assertTrue(json(aviso).path("erro").asText().contains(String.valueOf(numero)));

        assertOk(post("/api/caixas/encerrar", Map.of("numeroCaixa", numeroCaixa, "valorContado", "0", "observacao", "",
                "deixarComandasAbertas", true), gerente));
        assertBig("5", totalComanda(numero));
    }

    @Test
    void listaDeComandasAgregadaMantemTotaisEDetalhes() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "9");
        int inicio = numerosDeComandaLivres(1000, 8999, 12);
        assertOk(post("/api/produtos/revenda", revenda("Agregacao " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        for (int n = 0; n < 12; n++) {
            long venda = json(assertOk(post("/api/comandas/" + (inicio+n) + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
            if (n % 3 != 0) {
                assertOk(post("/api/vendas/" + venda + "/itens", Map.of("variacaoId", variacao, "quantidade", String.valueOf(n)), caixa));
            }
        }
        JsonNode lista = json(assertOk(get("/api/comandas", caixa)));
        for (int n = 0; n < 12; n++) {
            final int numero = inicio+n;
            JsonNode resumo = java.util.stream.StreamSupport.stream(lista.spliterator(), false)
                    .filter(c -> c.path("numero").asInt() == numero).findFirst().orElseThrow();
            JsonNode detalhe = json(assertOk(get("/api/comandas/" + numero, caixa)));
            assertEquals(detalhe.path("vendaId"), resumo.path("vendaId"));
            assertEquals(0, detalhe.path("total").decimalValue().compareTo(resumo.path("total").decimalValue()));
            assertEquals(0, detalhe.path("itens").decimalValue().compareTo(resumo.path("itens").decimalValue()));
            assertBig(String.valueOf(n % 3 == 0 ? 0 : n * 5), resumo.path("total").decimalValue());
        }
    }

    @Test
    void pedidoMobileIdempotenteAbreUmaVezEReproduzReciboAposReutilizacao() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "2");
        int numero = numerosDeComandaLivres(9000, 9899, 1);
        assertOk(post("/api/produtos/revenda", revenda("Mobile idempotente " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        String rota = "/api/comandas/" + numero + "/lancar";
        String chave = "mobile-" + sufixo;
        var corpo = Map.of("vendaEsperada", 0, "cliente", "Cliente original",
                "itens", List.of(Map.of("variacaoId", variacao, "quantidade", "2")));
        String recuperar = "/api/comandas/" + numero + "/recuperar-lancamento";
        var observada = Map.of("vendaEsperada", 0);
        String bloqueada = chave + "-bloqueada";
        JsonNode cancelada = json(assertOk(postIdempotente(recuperar, observada, caixa, bloqueada)));
        assertTrue(cancelada.path("cancelada").asBoolean());
        assertEquals(cancelada, json(assertOk(postIdempotente(recuperar, observada, caixa, bloqueada))));
        assertTrue(postIdempotente(rota, corpo, caixa, bloqueada).getStatusCode().is4xxClientError());
        assertTrue(get("/api/comandas/" + numero, caixa).getStatusCode().is4xxClientError());
        assertTrue(postIdempotente(recuperar, observada, gerente, bloqueada).getStatusCode().is4xxClientError());
        var concorrentes = executarEmParalelo(
                () -> postIdempotente(rota, corpo, caixa, chave),
                () -> postIdempotente(rota, corpo, caixa, chave));
        assertTrue(concorrentes.stream().anyMatch(r -> r.getStatusCode().is2xxSuccessful()));
        assertTrue(concorrentes.stream().allMatch(r -> r.getStatusCode().is2xxSuccessful() || r.getStatusCode().is4xxClientError()));
        JsonNode recibo = json(assertOk(postIdempotente(rota, corpo, caixa, chave)));
        long venda = recibo.path("vendaId").asLong();
        assertTrue(venda > 0);
        assertEquals(numero, recibo.path("numero").asInt());
        JsonNode recuperada = json(assertOk(postIdempotente(recuperar, observada, caixa, chave)));
        assertTrue(recuperada.path("executada").asBoolean());
        assertEquals(venda, recuperada.path("vendaId").asLong());
        assertBig("10", totalComanda(numero));
        assertTrue(postIdempotente(rota, corpo, gerente, chave).getStatusCode().is4xxClientError());
        assertTrue(postIdempotente(rota, Map.of("vendaEsperada", 0, "cliente", "Outro",
                "itens", corpo.get("itens")), caixa, chave).getStatusCode().is4xxClientError());
        JsonNode detalhe = json(assertOk(get("/api/vendas/" + venda, caixa)));
        long item = detalhe.path("itens").get(0).path("id").asLong();
        assertOk(post("/api/comandas/" + numero + "/retirar", Map.of("motivo", "Teste de fechamento",
                "itens", List.of(Map.of("itemId", item, "quantidade", "2"))), gerente));
        long nova = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of("cliente", "Novo cliente"), caixa))).path("vendaId").asLong();
        assertTrue(venda != nova);
        assertEquals(recibo, json(assertOk(postIdempotente(rota, corpo, caixa, chave))));
        assertBig("0", totalComanda(numero));
    }

    @Test
    void recuperacaoMobileConcorrenteComPrimeiroPedidoDecideUmaUnicaVez() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "3");
        int numero = numerosDeComandaLivres(9000, 9899, 1);
        assertOk(post("/api/produtos/revenda", revenda("Mobile concorrente " + sufixo, ean, ""), gerente));
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        String rota = "/api/comandas/" + numero + "/lancar";
        String recuperar = "/api/comandas/" + numero + "/recuperar-lancamento";
        String chave = "mobile-disputa-" + sufixo;
        var corpo = Map.of("vendaEsperada", 0, "itens", List.of(Map.of("variacaoId", variacao, "quantidade", "1")));
        var observada = Map.of("vendaEsperada", 0);
        var respostas = executarEmParalelo(
                () -> postIdempotente(rota, corpo, caixa, chave),
                () -> postIdempotente(recuperar, observada, caixa, chave));
        assertTrue(respostas.stream().anyMatch(r -> r.getStatusCode().is2xxSuccessful()));
        assertTrue(respostas.stream().allMatch(r -> r.getStatusCode().is2xxSuccessful() || r.getStatusCode().is4xxClientError()));
        JsonNode recibo = json(assertOk(postIdempotente(recuperar, observada, caixa, chave)));
        assertTrue(recibo.path("executada").asBoolean() != recibo.path("cancelada").asBoolean());
        if (recibo.path("executada").asBoolean()) {
            assertBig("5", totalComanda(numero));
            assertOk(postIdempotente(rota, corpo, caixa, chave));
            assertBig("5", totalComanda(numero));
        } else {
            assertEquals(null, totalComanda(numero));
            assertTrue(postIdempotente(rota, corpo, caixa, chave).getStatusCode().is4xxClientError());
            assertEquals(null, totalComanda(numero));
        }
        assertEquals(recibo, json(assertOk(postIdempotente(recuperar, observada, caixa, chave))));
        assertTrue(postIdempotente("/api/comandas/" + (numero+1) + "/recuperar-lancamento",
                observada, caixa, chave).getStatusCode().is4xxClientError());
    }

    @Test
    void pedidoDoCelularAbreAComandaESomaNaMesmaLinha() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "5");
        int numero = numerosDeComandaLivres(9000, 9899, 1);
        json(assertOk(post("/api/produtos/revenda", revenda("Celular " + sufixo, eanLata, ""), gerente)));
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();

        assertTrue(get("/api/comandas/" + numero, caixa).getStatusCode().is4xxClientError(), "Ainda não aberta");
        JsonNode primeiro = json(assertOk(post("/api/comandas/" + numero + "/lancar",
                Map.of("itens", List.of(Map.of("variacaoId", gelada, "quantidade", "2"))), caixa)));
        assertEquals(numero, primeiro.path("numero").asInt());
        assertBig("10", primeiro.path("total").decimalValue());
        assertEquals(1, primeiro.path("linhas").size());

        JsonNode segundo = json(assertOk(post("/api/comandas/" + numero + "/lancar",
                Map.of("itens", List.of(Map.of("variacaoId", gelada, "quantidade", "1"))), caixa)));
        assertBig("15", segundo.path("total").decimalValue());
        assertEquals(1, segundo.path("linhas").size(), "A mesma lata soma na mesma linha");
        assertBig("3", segundo.path("linhas").get(0).path("quantidade").decimalValue());

        assertTrue(post("/api/comandas/" + numero + "/lancar", Map.of("itens", List.of()), caixa)
                .getStatusCode().is4xxClientError(), "Pedido vazio");
        assertTrue(post("/api/comandas/" + numero + "/lancar", Map.of("itens", List.of(
                Map.of("variacaoId", gelada, "quantidade", "1"),
                Map.of("variacaoId", 0, "quantidade", "0"))), caixa).getStatusCode().is4xxClientError(),
                "Pedido parcialmente invalido nao pode lançar uma parte");
        assertTrue(post("/api/comandas/" + numero + "/lancar", Map.of("itens", List.of(
                Map.of("variacaoId", gelada, "quantidade", "0.0000001"))), caixa).getStatusCode().is4xxClientError());
        assertBig("15", json(assertOk(get("/api/comandas/" + numero, caixa))).path("total").decimalValue());
        assertBig("15", totalComanda(numero));
    }

    @Test
    void teclasRapidasGuardamOProdutoEPedemGerenteParaMudar() throws Exception {
        String sufixo = sufixoUnico();
        String eanGelo = ean13(sufixo + "4");
        json(assertOk(post("/api/produtos/revenda", revenda("Gelo " + sufixo, eanGelo, ""), gerente)));
        long gelo = json(assertOk(get("/api/pdv/codigos/" + eanGelo, caixa))).path("variacao").path("variacaoId").asLong();
        Map<String, Object> teclas = Map.of("teclas", List.of(Map.of("posicao", 1, "variacaoId", gelo)));

        assertEquals(HttpStatus.FORBIDDEN, put("/api/pdv/teclas", teclas, caixa).getStatusCode(), "Operadora sozinha não muda");
        JsonNode salvas = json(assertOk(put("/api/pdv/teclas", Map.of("teclas", teclas.get("teclas"),
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")), caixa)));
        assertEquals(1, salvas.size());
        assertEquals(gelo, salvas.get(0).path("variacaoId").asLong());

        JsonNode lidas = json(assertOk(get("/api/pdv/teclas", caixa)));
        assertEquals(1, lidas.get(0).path("posicao").asInt());
        assertEquals(gelo, lidas.get(0).path("variacaoId").asLong());
        assertTrue(lidas.get(0).path("precoVenda").decimalValue().signum() > 0);
        assertTrue(json(assertOk(get("/api/pdv/teclas/opcoes", caixa))).size() > 0);

        assertTrue(put("/api/pdv/teclas", Map.of("teclas", List.of(Map.of("posicao", 9, "variacaoId", gelo))), gerente)
                .getStatusCode().is4xxClientError(), "Só há 8 teclas");
        assertOk(put("/api/pdv/teclas", Map.of("teclas", List.of()), gerente));
        assertEquals(0, json(assertOk(get("/api/pdv/teclas", caixa))).size());
    }

    private BigDecimal totalComanda(int numero) throws Exception {
        for (JsonNode c : json(assertOk(get("/api/comandas", caixa)))) {
            if (c.path("numero").asInt() == numero) return c.path("total").decimalValue();
        }
        return null;
    }

    @Test
    void comandaGuardaOsItensEFechaQuandoPaga() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "1");
        int numeroCaixa = numeroCaixaUnico();
        int numero = numerosDeComandaLivres(1000, 8999, 1);
        JsonNode cadastro = json(assertOk(post("/api/produtos/revenda", revenda("Comanda " + sufixo, eanLata, ""), gerente)));
        int produtoId = cadastro.path("produtoId").asInt();
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();
        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 0), caixa));

        // Bipar o cartão abre; bipar de novo retoma a mesma comanda.
        JsonNode aberta = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa)));
        long vendaId = aberta.path("vendaId").asLong();
        assertEquals(vendaId, json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong());
        assertTrue(post("/api/comandas/0/abrir", Map.of(), caixa).getStatusCode().is4xxClientError(), "Número fora da faixa");

        // Os pedidos entram ao longo do consumo, pelas rotas de sempre da venda.
        assertOk(post("/api/vendas/" + vendaId + "/itens", Map.of("variacaoId", gelada, "quantidade", "2"), caixa));
        assertOk(post("/api/vendas/" + vendaId + "/itens", Map.of("variacaoId", gelada, "quantidade", "1"), caixa));
        assertEquals(24, quantidadeNaTelaDeEstoque(produtoId), "Consumo ainda não pago não baixa o estoque");
        JsonNode lista = json(assertOk(get("/api/comandas", caixa)));
        JsonNode resumo = null;
        for (JsonNode c : lista) if (c.path("numero").asInt() == numero) resumo = c;
        assertTrue(resumo != null, "Comanda aparece entre as abertas");
        assertBig("15", resumo.path("total").decimalValue());
        assertBig("3", resumo.path("itens").decimalValue());
        assertTrue(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa).getStatusCode().is2xxSuccessful());
        assertEquals(422 / 100, delete("/api/comandas/" + numero, caixa).getStatusCode().value() / 100,
                "Comanda com itens não se exclui");

        // Pagar fecha a comanda, baixa o estoque e libera o número.
        assertOk(postIdempotente("/api/vendas/" + vendaId + "/finalizar", Map.of(
                "numeroCaixaLegado", numeroCaixa, "pagamentos", List.of(Map.of("forma", "PIX", "valor", "15.00"))
        ), caixa, "pag-comanda-" + sufixo));
        assertEquals(21, quantidadeNaTelaDeEstoque(produtoId));
        for (JsonNode c : json(assertOk(get("/api/comandas", caixa)))) {
            assertFalse(c.path("numero").asInt() == numero, "Comanda paga sai da lista");
        }
        long novaVenda = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        assertTrue(novaVenda != vendaId, "O mesmo cartão abre uma comanda nova");
        assertEquals(204, delete("/api/comandas/" + numero, caixa).getStatusCode().value(), "Comanda vazia se exclui");
        String historico = "/api/comandas/historico?numero=" + numero;
        assertEquals(HttpStatus.FORBIDDEN, get(historico, caixa).getStatusCode());
        JsonNode pagina = json(assertOk(get(historico, gerente)));
        assertEquals(0, pagina.path("pagina").asInt());
        JsonNode registros = pagina.path("registros");
        JsonNode paga = null, cancelada = null;
        for (JsonNode registro : registros) {
            if (registro.path("vendaId").asLong() == vendaId) paga = registro;
            if (registro.path("vendaId").asLong() == novaVenda) cancelada = registro;
        }
        assertNotNull(paga); assertNotNull(cancelada);
        assertEquals("FECHADA", paga.path("status").asText());
        assertEquals("FINALIZADA", paga.path("statusVenda").asText());
        assertBig("15", paga.path("valorTotal").decimalValue());
        assertEquals(caixa.getRu(), paga.path("abertaPor").asLong());
        assertEquals(caixa.getRu(), paga.path("finalizadaPor").asLong());
        assertEquals("CANCELADA", cancelada.path("status").asText());
        for (JsonNode registro : json(assertOk(get(historico + "&status=FECHADA", gerente))).path("registros"))
            assertEquals("FECHADA", registro.path("status").asText());
        assertTrue(get(historico + "&status=ABERTA", gerente).getStatusCode().is4xxClientError());
        assertTrue(get(historico + "&pagina=-1", gerente).getStatusCode().is4xxClientError());
        assertTrue(get(historico + "&inicio=2020-01-01&fim=2020-02-02", gerente).getStatusCode().is4xxClientError());
    }

    @Test
    void finalizacaoDeComandaNoServicoFechaCartaoERepeticaoNaoFechaNovoCliente() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "8");
        int numero = numerosDeComandaLivres(1000, 8999, 1);
        int numeroCaixa = numeroCaixaUnico();
        JsonNode cadastro = json(assertOk(post("/api/produtos/revenda", revenda("Finalizacao atomica " + sufixo, ean, ""), gerente)));
        int produto = cadastro.path("produtoId").asInt();
        long variacao = json(assertOk(get("/api/pdv/codigos/" + ean, caixa))).path("variacao").path("variacaoId").asLong();
        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 0), caixa));
        long venda = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("vendaId").asLong();
        assertOk(post("/api/vendas/" + venda + "/itens", Map.of("variacaoId", variacao, "quantidade", "1"), caixa));

        // Falha de pagamento não pode liberar o cartão nem baixar estoque.
        var incompleto = List.of(new service.IntegracaoCaixaLegadoService.PagamentoInput(
                model.FormaPagamento.PIX, new BigDecimal("1.00"), null, null));
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () ->
                finalizacaoVendaService.finalizar(caixa, venda, "atomica-invalida-" + sufixo, numeroCaixa, incompleto));
        assertBig("5", totalComanda(numero));
        assertEquals(24, quantidadeNaTelaDeEstoque(produto));
        assertEquals("RASCUNHO", jdbc.queryForObject("select status from vendas where id = ?", String.class, venda));

        // Chama o serviço diretamente, sem passar pelo controller que antes fechava o cartão.
        var pagamentos = List.of(new service.IntegracaoCaixaLegadoService.PagamentoInput(
                model.FormaPagamento.PIX, new BigDecimal("5.00"), null, null));
        String chave = "atomica-" + sufixo;
        assertEquals(model.StatusVenda.FINALIZADA, finalizacaoVendaService.finalizar(caixa, venda, chave, numeroCaixa, pagamentos).getStatus());
        assertEquals("FECHADA", jdbc.queryForObject("select status from comandas where venda_id = ?", String.class, venda));
        assertEquals(null, totalComanda(numero));
        assertEquals(23, quantidadeNaTelaDeEstoque(produto));

        long nova = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of("cliente", "Novo cliente"), caixa))).path("vendaId").asLong();
        assertTrue(nova != venda);
        assertEquals(model.StatusVenda.FINALIZADA, finalizacaoVendaService.finalizar(caixa, venda, chave, numeroCaixa, pagamentos).getStatus());
        assertEquals("ABERTA", jdbc.queryForObject("select status from comandas where venda_id = ?", String.class, nova));
        assertEquals(23, quantidadeNaTelaDeEstoque(produto), "Retry nao baixa estoque novamente");
        assertEquals("Novo cliente", clienteNaLista(numero));
    }

    @Test
    void nomeDoClienteFicaJuntoDaComanda() throws Exception {
        int numero = numerosDeComandaLivres(1000, 8999, 1);
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "1");
        assertOk(post("/api/produtos/revenda", revenda("Cliente " + sufixo, eanLata, ""), gerente));
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();

        // Abre com o nome, sem espaços sobrando; bipar de novo sem nome não apaga.
        JsonNode aberta = json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of("cliente", "  João   da Silva "), caixa)));
        assertEquals("João da Silva", aberta.path("cliente").asText());
        assertEquals("João da Silva", json(assertOk(post("/api/comandas/" + numero + "/abrir", Map.of(), caixa))).path("cliente").asText());
        assertEquals("João da Silva", clienteNaLista(numero));
        assertEquals("João da Silva", json(assertOk(get("/api/comandas/" + numero, caixa))).path("cliente").asText());

        // Corrigir, nome longo demais recusado, e apagar.
        assertEquals("Carla", json(assertOk(put("/api/comandas/" + numero + "/cliente", Map.of("cliente", "Carla"), caixa))).path("cliente").asText());
        assertEquals(400, put("/api/comandas/" + numero + "/cliente", Map.of("cliente", "x".repeat(61)), caixa).getStatusCode().value());
        assertEquals("Carla", clienteNaLista(numero));
        assertTrue(json(assertOk(put("/api/comandas/" + numero + "/cliente", Map.of("cliente", " "), caixa))).path("cliente").isNull());

        // O celular manda o nome junto do primeiro pedido.
        int outra = numerosDeComandaLivres(1000, 8999, 1);
        JsonNode pedido = json(assertOk(post("/api/comandas/" + outra + "/lancar", Map.of(
                "itens", List.of(Map.of("variacaoId", gelada, "quantidade", "1")), "cliente", "Mesa da varanda"), caixa)));
        assertEquals("Mesa da varanda", pedido.path("cliente").asText());
        assertTrue(post("/api/comandas/" + outra + "/lancar", Map.of(
                "itens", List.of(Map.of("variacaoId", gelada, "quantidade", "1")), "cliente", "y".repeat(61)), caixa)
                .getStatusCode().is4xxClientError(), "Nome inválido não lança nada");
        assertBig("1", json(assertOk(get("/api/comandas/" + outra, caixa))).path("itens").decimalValue());
        assertEquals(204, delete("/api/comandas/" + numero, caixa).getStatusCode().value());
    }

    private String clienteNaLista(int numero) throws Exception {
        for (JsonNode c : json(assertOk(get("/api/comandas", caixa)))) {
            if (c.path("numero").asInt() == numero) return c.path("cliente").isNull() ? null : c.path("cliente").asText();
        }
        return null;
    }

    @Test
    void folhaDeCodigosCriaCodigoDaLojaParaQuemNaoTem() throws Exception {
        String sufixo = sufixoUnico();
        JsonNode cadastro = json(assertOk(post("/api/produtos/revenda", revenda("Copo " + sufixo, "", ""), gerente)));
        String nome = "Copo " + sufixo;
        boolean faltava = false;
        for (JsonNode v : json(assertOk(get("/api/pdv/codigos/sem-codigo", caixa)))) {
            faltava |= nome.equals(v.path("itemNome").asText());
        }
        assertTrue(faltava, "Produto sem código aparece na lista do que falta");

        assertEquals(HttpStatus.FORBIDDEN, post("/api/pdv/codigos/gerar-internos", Map.of(), caixa).getStatusCode());
        JsonNode criados = json(assertOk(post("/api/pdv/codigos/gerar-internos", Map.of(), gerente)));
        String codigo = null;
        for (JsonNode c : criados) {
            if (nome.equals(c.path("variacao").path("itemNome").asText())) codigo = c.path("codigo").asText();
        }
        assertTrue(codigo != null && codigo.matches("20\\d{11}"), "Código da loja: " + codigo);
        assertEquals(nome, json(assertOk(get("/api/pdv/codigos/" + codigo, caixa))).path("variacao").path("itemNome").asText());
        for (JsonNode v : json(assertOk(get("/api/pdv/codigos/sem-codigo", caixa)))) {
            assertFalse(nome.equals(v.path("itemNome").asText()), "Depois de criar, não falta mais");
        }
        assertTrue(cadastro.path("produtoId").asInt() > 0);
    }

    @Test
    void caixaCadastraCodigoDesconhecidoSoComOGerente() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "7");
        String outroEan = ean13(sufixo + "8");
        Map<String, Object> autorizacao = Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234");
        Map<String, Object> produto = revenda("Gelo " + sufixo, ean, "");

        assertEquals(HttpStatus.FORBIDDEN,
                post("/api/pdv/cadastro/produto", Map.of("produto", produto), caixa).getStatusCode(),
                "Sem o gerente, a operadora não cadastra");
        JsonNode cadastro = json(assertOk(post("/api/pdv/cadastro/produto",
                Map.of("produto", produto, "autorizacao", autorizacao), caixa)));
        assertEquals(24, cadastro.path("quantidadeAtual").asInt());

        JsonNode leitura = json(assertOk(get("/api/pdv/codigos/" + ean, caixa)));
        assertEquals("Gelada", leitura.path("variacao").path("variacaoNome").asText());
        long natural = leitura.path("alternativas").get(0).path("variacaoId").asLong();

        // Código novo para um produto que já existe.
        assertEquals(HttpStatus.FORBIDDEN, post("/api/pdv/cadastro/codigo",
                Map.of("codigo", outroEan, "variacaoId", natural), caixa).getStatusCode());
        assertOk(post("/api/pdv/cadastro/codigo",
                Map.of("codigo", outroEan, "variacaoId", natural, "autorizacao", autorizacao), caixa));
        assertEquals(natural, json(assertOk(get("/api/pdv/codigos/" + outroEan, caixa)))
                .path("variacao").path("variacaoId").asLong());

        // O gerente sozinho não precisa de autorização; o mesmo vínculo não se repete.
        assertTrue(post("/api/pdv/cadastro/codigo",
                Map.of("codigo", outroEan, "variacaoId", natural), gerente).getStatusCode().is4xxClientError());
        // Código inválido é recusado.
        assertTrue(post("/api/pdv/cadastro/codigo",
                Map.of("codigo", "7891000100999", "variacaoId", natural), gerente).getStatusCode().is4xxClientError());
    }

    @Test
    void descontoNoPagamentoPedeGerenteEFechaOTotalExato() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "1");
        String eanFardo = ean13(sufixo + "2");
        int numeroCaixa = numeroCaixaUnico();
        JsonNode cadastro = json(assertOk(post("/api/produtos/revenda", revenda("Desconto " + sufixo, eanLata, eanFardo), gerente)));
        int produtoId = cadastro.path("produtoId").asInt();
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();
        long fardo = json(assertOk(get("/api/pdv/codigos/" + eanFardo, caixa))).path("variacao").path("variacaoId").asLong();

        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 0), caixa));
        // 3 geladas (15,00) + 1 fardo (40,00) = 55,00; o cliente pede "faz por 50".
        long vendaId = json(assertOk(post("/api/vendas", Map.of("filialId", 1, "canal", "BALCAO", "itens", List.of(
                Map.of("variacaoId", gelada, "quantidade", "3"),
                Map.of("variacaoId", fardo, "quantidade", "1"))), caixa))).path("id").asLong();

        assertEquals(HttpStatus.FORBIDDEN, post("/api/vendas/" + vendaId + "/desconto",
                Map.of("valor", "5.00"), caixa).getStatusCode(), "Sem o gerente, a operadora não dá desconto");
        assertEquals(HttpStatus.BAD_REQUEST.value() / 100, post("/api/vendas/" + vendaId + "/desconto", Map.of(
                "valor", "55.00",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")), caixa).getStatusCode().value() / 100,
                "Desconto do total inteiro é recusado");

        JsonNode comDesconto = json(assertOk(post("/api/vendas/" + vendaId + "/desconto", Map.of(
                "valor", "5.00",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")), caixa)));
        BigDecimal soma = BigDecimal.ZERO;
        for (JsonNode item : comDesconto.path("itens")) soma = soma.add(item.path("subtotal").decimalValue());
        assertBig("50", soma.setScale(2, java.math.RoundingMode.HALF_UP));

        // Retirar é livre; aplicar de novo em porcentagem (10% de 55 = 5,50) pelo gerente sozinho.
        assertOk(post("/api/vendas/" + vendaId + "/desconto", Map.of("valor", "0"), caixa));
        assertOk(post("/api/vendas/" + vendaId + "/desconto", Map.of("percentual", "10"), gerente));
        assertOk(post("/api/vendas/" + vendaId + "/desconto", Map.of(
                "valor", "5.00",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")), caixa));

        // Pagamento do total com desconto; a soma diferente seria recusada.
        Map<String, Object> dinheiro = new LinkedHashMap<>();
        dinheiro.put("forma", "DINHEIRO");
        dinheiro.put("valor", "50.00");
        dinheiro.put("valorRecebido", "50.00");
        JsonNode finalizada = json(assertOk(postIdempotente("/api/vendas/" + vendaId + "/finalizar", Map.of(
                "numeroCaixaLegado", numeroCaixa, "pagamentos", List.of(dinheiro)), caixa, "pag-desc-" + sufixo)));
        assertBig("55", finalizada.path("subtotal").decimalValue().setScale(0, java.math.RoundingMode.HALF_UP));
        assertBig("5.00", finalizada.path("descontoTotal").decimalValue().setScale(2, java.math.RoundingMode.HALF_UP));
        assertBig("50.00", finalizada.path("valorTotal").decimalValue().setScale(2, java.math.RoundingMode.HALF_UP));
        assertBig("50", caixaAberto(numeroCaixa).path("dinheiroNaGaveta").decimalValue());
        assertEquals(24 - 3 - 12, quantidadeNaTelaDeEstoque(produtoId));

        // O relatório do dia já conta a venda e o desconto; o caixa não vê o relatório.
        JsonNode relatorio = json(assertOk(get("/api/relatorios/dia", gerente)));
        assertTrue(relatorio.path("resumo").path("liquido").decimalValue().compareTo(new BigDecimal("50")) >= 0);
        assertTrue(relatorio.path("resumo").path("descontos").decimalValue().compareTo(new BigDecimal("5")) >= 0);
        assertEquals(HttpStatus.FORBIDDEN, get("/api/relatorios/dia", caixa).getStatusCode());
        assertTrue(get("/api/relatorios/dia?data=ontem", gerente).getStatusCode().is4xxClientError());
        assertOk(get("/api/relatorios/mes", gerente));
        JsonNode abc = json(assertOk(get("/api/relatorios/abc", gerente)));
        assertEquals(30, abc.path("dias").asInt());
        assertTrue(abc.path("linhas").size() > 0);
        assertTrue(get("/api/relatorios/abc?inicio=2026-11-10&fim=2026-11-01", gerente).getStatusCode().is4xxClientError());
        assertEquals(HttpStatus.FORBIDDEN, get("/api/relatorios/abc", caixa).getStatusCode());

        // O resumo por operador mostra a venda e o desconto no nome de quem operou.
        JsonNode resumo = json(assertOk(get("/api/caixas/sessoes/" + caixaAberto(numeroCaixa).path("caixaId").asLong()
                + "/resumo-operadores", caixa)));
        assertEquals(1, resumo.size());
        assertTrue(resumo.get(0).path("operador").asText().contains("Ana"));
        assertEquals(1, resumo.get(0).path("vendas").asInt());
        assertBig("50", resumo.get(0).path("vendido").decimalValue());
        assertBig("5", resumo.get(0).path("descontos").decimalValue());

        // Depois de finalizar, não muda mais.
        assertTrue(post("/api/vendas/" + vendaId + "/desconto", Map.of("valor", "1.00"), gerente).getStatusCode().is4xxClientError());
    }

    @Test
    void operadoraCancelaVendaSoComAutorizacaoEADevolucaoSaiDaFormaPaga() throws Exception {
        String sufixo = sufixoUnico();
        String eanLata = ean13(sufixo + "1");
        int numeroCaixa = numeroCaixaUnico();
        JsonNode cadastro = json(assertOk(post("/api/produtos/revenda", revenda(
                "Cancelavel " + sufixo, eanLata, ""), gerente)));
        int produtoId = cadastro.path("produtoId").asInt();
        long gelada = json(assertOk(get("/api/pdv/codigos/" + eanLata, caixa))).path("variacao").path("variacaoId").asLong();

        assertOk(post("/api/caixas/abrir", Map.of("numeroCaixa", numeroCaixa, "saldoInicial", 20), caixa));
        long vendaId = json(assertOk(post("/api/vendas", Map.of("filialId", 1, "canal", "BALCAO", "itens", List.of(
                Map.of("variacaoId", gelada, "quantidade", "2"))), caixa))).path("id").asLong();
        Map<String, Object> dinheiro = new LinkedHashMap<>();
        dinheiro.put("forma", "DINHEIRO");
        dinheiro.put("valor", "6.00");
        dinheiro.put("valorRecebido", "6.00");
        assertOk(postIdempotente("/api/vendas/" + vendaId + "/finalizar", Map.of(
                "numeroCaixaLegado", numeroCaixa,
                "pagamentos", List.of(Map.of("forma", "PIX", "valor", "4.00"), dinheiro)
        ), caixa, "pag-" + sufixo));
        assertEquals(22, quantidadeNaTelaDeEstoque(produtoId));
        assertBig("26", caixaAberto(numeroCaixa).path("dinheiroNaGaveta").decimalValue());

        // Sem o gerente, a operadora não cancela.
        ResponseEntity<String> semGerente = postIdempotente("/api/vendas/" + vendaId + "/cancelar",
                Map.of("motivo", "Cliente desistiu"), caixa, "cancelar-sem-" + sufixo);
        assertEquals(HttpStatus.FORBIDDEN, semGerente.getStatusCode(), semGerente.getBody());
        assertEquals(22, quantidadeNaTelaDeEstoque(produtoId));

        assertOk(postIdempotente("/api/vendas/" + vendaId + "/cancelar", Map.of(
                "motivo", "Cliente desistiu",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")
        ), caixa, "cancelar-" + sufixo));

        // Estoque volta, a gaveta devolve só a parte em dinheiro e o estorno fica no caixa da operadora.
        assertEquals(24, quantidadeNaTelaDeEstoque(produtoId));
        JsonNode sessao = caixaAberto(numeroCaixa);
        assertBig("20", sessao.path("dinheiroNaGaveta").decimalValue());
        assertBig("0", sessao.path("totalVendas").decimalValue());
        assertBig("0", sessao.path("vendasPorForma").path("PIX").decimalValue());
        JsonNode movimentos = json(assertOk(get("/api/caixas/sessoes/" + sessao.path("caixaId").asLong() + "/movimentacoes", caixa)));
        int estornos = 0;
        for (JsonNode movimento : movimentos) {
            if (!"ESTORNO_VENDA".equals(movimento.path("tipo").asText())) continue;
            estornos++;
            assertEquals(vendaId, movimento.path("vendaId").asLong());
            assertTrue(movimento.path("descricao").asText().contains("autorizado por Admin Superior"), movimento.toString());
            assertTrue(movimento.path("operador").asText().contains("Ana"), movimento.toString());
        }
        assertEquals(2, estornos, "Um estorno por forma paga");

        JsonNode cancelada = json(assertOk(get("/api/vendas/" + vendaId, caixa)));
        assertEquals("CANCELADA", cancelada.path("status").asText());
        ResponseEntity<String> deNovo = postIdempotente("/api/vendas/" + vendaId + "/cancelar", Map.of(
                "motivo", "De novo",
                "autorizacao", Map.of("nome", "Admin", "sobrenome", "Superior", "senha", "1234")
        ), caixa, "cancelar-de-novo-" + sufixo);
        assertTrue(deNovo.getStatusCode().is4xxClientError(), "Venda cancelada não cancela de novo: " + deNovo.getBody());
    }

    @Test
    void codigoRepetidoEInvalidoSaoRecusadosPelaApi() throws Exception {
        String sufixo = sufixoUnico();
        String ean = ean13(sufixo + "3");
        assertOk(post("/api/produtos/revenda", revenda("Refri teste " + sufixo, ean, ""), gerente));

        ResponseEntity<String> repetido = post("/api/produtos/revenda", revenda("Outro refri " + sufixo, ean, ""), gerente);
        assertEquals(HttpStatus.CONFLICT, repetido.getStatusCode(), repetido.getBody());

        // Último dígito trocado: o verificador não confere.
        char ultimo = ean.charAt(12);
        String invalido = ean.substring(0, 12) + (ultimo == '9' ? '0' : (char) (ultimo + 1));
        ResponseEntity<String> errado = post("/api/produtos/revenda", revenda("Mais um refri " + sufixo, invalido, ""), gerente);
        assertEquals(HttpStatus.BAD_REQUEST, errado.getStatusCode(), errado.getBody());
    }

    @Test
    void importarXmlCriaProdutoVendeEReconheceNaSegundaNota() throws Exception {
        String sufixo = sufixoUnico();
        long numero = Long.parseLong(sufixo);
        String codigo = "P" + sufixo;
        String eanUnidade = ean13(sufixo + "4");
        String eanCaixa = ean13(sufixo + "5");
        service.NfeXmlExemplo.Linha linha = new service.NfeXmlExemplo.Linha(
                codigo, "CERV TESTE LT 350ML", eanCaixa, eanUnidade, "CX", "5.0000", "UN", "60.0000", "150.00", null);
        String primeira = service.NfeXmlExemplo.nota(numero, linha);

        // Operadora de caixa não importa nota.
        assertEquals(HttpStatus.FORBIDDEN,
                post("/api/notas/importacao/previa", Map.of("xml", primeira), caixa).getStatusCode());

        // A prévia entende 5 CX = 60 UN e ainda não conhece o produto.
        JsonNode previa = json(assertOk(post("/api/notas/importacao/previa", Map.of("xml", primeira), gerente)));
        JsonNode itemPrevia = previa.path("itens").get(0);
        assertEquals(12, itemPrevia.path("unidadesPorEmbalagem").asInt());
        assertFalse(itemPrevia.path("conferir").asBoolean());
        assertTrue(itemPrevia.path("produtoId").isNull());
        assertEquals("22030000", itemPrevia.path("ncm").asText());

        Map<String, Object> criar = new LinkedHashMap<>();
        criar.put("numeroItem", 1);
        criar.put("acao", "CRIAR");
        criar.put("unidadesPorEmbalagem", 12);
        criar.put("nome", "Cerveja importada " + sufixo);
        criar.put("precoVenda", "4.00");
        criar.put("precoGelado", "5.00");
        criar.put("precoFardo", "40.00");
        JsonNode resultado = json(assertOk(post("/api/notas/importacao",
                Map.of("xml", primeira, "itens", List.of(criar)), gerente)));
        assertEquals(60, resultado.path("unidades").asInt());
        assertEquals(1, resultado.path("produtosCriados").asInt());

        // Os códigos da nota já funcionam no caixa: a lata leva à gelada e a caixa ao fardo de 12.
        JsonNode lata = json(assertOk(get("/api/pdv/codigos/" + eanUnidade, caixa)));
        assertEquals("Gelada", lata.path("variacao").path("variacaoNome").asText());
        JsonNode caixaFechada = json(assertOk(get("/api/pdv/codigos/" + eanCaixa, caixa)));
        assertBig("12", caixaFechada.path("variacao").path("quantidadeProdutoBase").decimalValue());

        int produtoId = lata.path("variacao").path("produtoId").asInt();
        assertEquals(60, quantidadeNaTelaDeEstoque(produtoId));
        JsonNode estoque = json(assertOk(get("/api/produtos/" + produtoId + "/estoque", gerente)));
        assertBig("60", estoque.path("quantidadeAtual").decimalValue());
        assertBig("2.50", estoque.path("custoMedio").decimalValue());

        // A nota aparece confirmada, com a chave de acesso.
        JsonNode nota = json(assertOk(get("/api/notas/" + resultado.path("notaId").asLong(), gerente)));
        assertEquals("CONFIRMADA", nota.path("status").asText());
        assertEquals(service.NfeXmlExemplo.chave(numero), nota.path("chaveAcesso").asText());

        // O produto vindo da nota vende no PDV.
        JsonNode venda = json(assertOk(post("/api/vendas", Map.of("filialId", 1, "canal", "BALCAO", "itens", List.of(
                Map.of("variacaoId", lata.path("variacao").path("variacaoId").asLong(), "quantidade", "1")
        )), caixa)));
        assertOk(postIdempotente("/api/vendas/" + venda.path("id").asLong() + "/finalizar", Map.of(), caixa, "xml-venda-" + sufixo));
        assertEquals(59, quantidadeNaTelaDeEstoque(produtoId));

        // Segunda nota do mesmo fornecedor: reconhecida pelo código dele, mesmo sem GTIN.
        String segunda = service.NfeXmlExemplo.nota(numero + 1, new service.NfeXmlExemplo.Linha(
                codigo, "CERV TESTE LT 350ML", "SEM GTIN", "SEM GTIN", "CX", "5", "CX", "5", "210.00", null));
        JsonNode segundaPrevia = json(assertOk(post("/api/notas/importacao/previa", Map.of("xml", segunda), gerente)));
        JsonNode segundoItem = segundaPrevia.path("itens").get(0);
        assertEquals("VINCULO", segundoItem.path("origem").asText());
        assertEquals(produtoId, segundoItem.path("produtoId").asInt());
        assertEquals(12, segundoItem.path("unidadesPorEmbalagem").asInt());

        assertOk(post("/api/notas/importacao", Map.of("xml", segunda, "itens", List.of(Map.of(
                "numeroItem", 1, "acao", "VINCULAR", "produtoId", produtoId, "unidadesPorEmbalagem", 12))), gerente));
        assertEquals(119, quantidadeNaTelaDeEstoque(produtoId));

        // A mesma nota não entra duas vezes.
        ResponseEntity<String> repetida = post("/api/notas/importacao", Map.of("xml", segunda, "itens", List.of(Map.of(
                "numeroItem", 1, "acao", "VINCULAR", "produtoId", produtoId, "unidadesPorEmbalagem", 12))), gerente);
        assertEquals(HttpStatus.CONFLICT, repetida.getStatusCode(), repetida.getBody());
        assertEquals(119, quantidadeNaTelaDeEstoque(produtoId));
        assertFalse(json(assertOk(post("/api/notas/importacao/previa", Map.of("xml", segunda), gerente)))
                .path("notaExistenteId").isNull());
    }

    @Test
    void importacaoComErroNaoDeixaNadaPelaMetade() throws Exception {
        String sufixo = sufixoUnico();
        long numero = Long.parseLong(sufixo);
        String nomeNovo = "Item que nao pode ficar " + sufixo;
        // Dois itens: o primeiro criaria um produto; o segundo falha por não dar unidades inteiras.
        String xml = service.NfeXmlExemplo.nota(numero,
                new service.NfeXmlExemplo.Linha("A" + sufixo, "NOVO", "SEM GTIN", "SEM GTIN", "UN", "2", "UN", "2", "10.00", null),
                new service.NfeXmlExemplo.Linha("B" + sufixo, "CHOPP", "SEM GTIN", "SEM GTIN", "L", "2.5", "L", "2.5", "10.00", null));
        Map<String, Object> primeiro = new LinkedHashMap<>();
        primeiro.put("numeroItem", 1);
        primeiro.put("acao", "CRIAR");
        primeiro.put("unidadesPorEmbalagem", 1);
        primeiro.put("nome", nomeNovo);
        primeiro.put("precoVenda", "9.00");
        Map<String, Object> segundo = new LinkedHashMap<>(primeiro);
        segundo.put("numeroItem", 2);
        segundo.put("nome", nomeNovo + " B");

        ResponseEntity<String> resposta = post("/api/notas/importacao", Map.of("xml", xml, "itens", List.of(primeiro, segundo)), gerente);

        assertEquals(HttpStatus.BAD_REQUEST, resposta.getStatusCode(), resposta.getBody());
        for (JsonNode produto : json(assertOk(get("/api/produtos", gerente)))) {
            assertFalse(nomeNovo.equals(produto.path("nome").asText()), "Importacao com erro deixou produto criado");
        }
        assertTrue(json(assertOk(post("/api/notas/importacao/previa", Map.of("xml", xml), gerente))).path("notaExistenteId").isNull());
    }

    private static Map<String, Object> revenda(String nome, String ean, String eanFardo) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nome", nome);
        body.put("codigoBarras", ean);
        body.put("precoVenda", "4.00");
        body.put("precoGelado", "5.00");
        body.put("custoUnitario", "2.50");
        body.put("quantidadeInicial", 24);
        body.put("quantidadeMinima", 6);
        body.put("fardo", Map.of("quantidadeUnidades", 12, "preco", "40.00", "codigoBarras", eanFardo));
        return body;
    }

    private static boolean contemCodigo(JsonNode lista, String codigo) {
        for (JsonNode item : lista) {
            if (codigo.equals(item.path("codigo").asText())) {
                return true;
            }
        }
        return false;
    }

    private int quantidadeNaTelaDeEstoque(int produtoId) throws Exception {
        return json(assertOk(get("/api/produtos/" + produtoId, gerente))).path("quantidadeAtual").asInt();
    }

    private JsonNode caixaAberto(int numero) throws Exception {
        for (JsonNode sessao : json(assertOk(get("/api/caixas", gerente)))) {
            if (sessao.path("numeroCaixa").asInt() == numero && "ABERTO".equals(sessao.path("status").asText())) {
                return sessao;
            }
        }
        throw new AssertionError("Caixa aberto nao encontrado: " + numero);
    }

    /** 11 dígitos únicos desta execução: a base de testes persiste entre classes. */
    private int numerosDeComandaLivres(int inicio, int fim, int quantidade) {
        var ocupados = new HashSet<>(jdbc.queryForList(
                "select numero from comandas where numero between ? and ?",
                Integer.class, inicio, fim));
        int consecutivos = 0;
        for (int numero = inicio; numero <= fim; numero++) {
            consecutivos = ocupados.contains(numero) ? 0 : consecutivos + 1;
            if (consecutivos == quantidade) {
                return numero - quantidade + 1;
            }
        }
        throw new IllegalStateException("Faixa de comandas de teste sem espaco disponivel.");
    }

    private static String sufixoUnico() {
        String tempo = String.valueOf(System.nanoTime());
        return tempo.substring(tempo.length() - 9) + String.format("%02d", SEQUENCIA.incrementAndGet() % 100);
    }

    private static int numeroCaixaUnico() {
        return 100_000 + (int) Math.floorMod(System.nanoTime(), 1_000_000_000L) + SEQUENCIA.incrementAndGet();
    }

    /** Monta um EAN-13 válido a partir de 12 dígitos. */
    private static String ean13(String base) {
        String corpo = (base + "000000000000").substring(0, 12);
        int soma = 0;
        for (int i = 0; i < 12; i++) {
            soma += (corpo.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return corpo + (10 - soma % 10) % 10;
    }

    private static void assertBig(String esperado, BigDecimal atual) {
        assertEquals(0, new BigDecimal(esperado).compareTo(atual), () -> "esperado " + esperado + " mas foi " + atual);
    }

    private static ResponseEntity<String> assertOk(ResponseEntity<String> resposta) {
        assertTrue(resposta.getStatusCode().is2xxSuccessful(), () -> resposta.getStatusCode() + ": " + resposta.getBody());
        return resposta;
    }

    private JsonNode json(ResponseEntity<String> resposta) throws Exception {
        return objectMapper.readTree(resposta.getBody());
    }

    private ResponseEntity<String> get(String path, Usuario usuario) {
        return restTemplate.exchange(url(path), HttpMethod.GET, new HttpEntity<>(headers(usuario)), String.class);
    }

    private ResponseEntity<String> post(String path, Object body, Usuario usuario) {
        return restTemplate.exchange(url(path), HttpMethod.POST, new HttpEntity<>(body, headers(usuario)), String.class);
    }

    private ResponseEntity<String> put(String path, Object body, Usuario usuario) {
        return restTemplate.exchange(url(path), HttpMethod.PUT, new HttpEntity<>(body, headers(usuario)), String.class);
    }

    private ResponseEntity<String> delete(String path, Usuario usuario) {
        return restTemplate.exchange(url(path), org.springframework.http.HttpMethod.DELETE, new HttpEntity<>(headers(usuario)), String.class);
    }

    private ResponseEntity<String> postIdempotente(String path, Object body, Usuario usuario, String chave) {
        HttpHeaders headers = headers(usuario);
        headers.set("Idempotency-Key", chave);
        return restTemplate.exchange(url(path), HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    private HttpHeaders headers(Usuario usuario) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-User-RU", String.valueOf(usuario.getRu()));
        return headers;
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
