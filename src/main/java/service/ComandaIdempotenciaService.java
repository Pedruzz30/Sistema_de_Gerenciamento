package service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import model.RegistroIdempotencia;
import model.Usuario;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import repository.RegistroIdempotenciaRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

/** Guarda o recibo da mutacao na mesma transacao que modifica as comandas. */
@Service
public class ComandaIdempotenciaService {
    private final ComandaService comandas;
    private final RegistroIdempotenciaRepository registros;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ComandaIdempotenciaService(ComandaService comandas, RegistroIdempotenciaRepository registros,
                                      JdbcTemplate jdbc, ObjectMapper json) {
        this.comandas = comandas;
        this.registros = registros;
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public ComandaService.Transferencia transferir(Usuario usuario, int numero, long venda,
                                                   List<ComandaService.ItemTransferido> itens, String chave,
                                                   Long vendaDestinoEsperada) {
        // Mantem o hash de clientes antigos, que nao enviavam a identidade do destino.
        Object payload = vendaDestinoEsperada == null ? Arrays.asList(usuario.getRu(), numero, venda, itens)
                : Arrays.asList(usuario.getRu(), numero, venda, itens, vendaDestinoEsperada);
        return executar("COMANDA_TRANSFERIR", venda, chave, usuario.getRu(), payload,
                ComandaService.Transferencia.class, () -> comandas.transferir(usuario, numero, venda, itens, vendaDestinoEsperada));
    }

    @Transactional
    public ComandaService.Retirada retirar(Usuario operador, Usuario autorizador, int numero, long venda,
                                           List<ComandaService.ItemRetirado> itens, String motivo, String chave) {
        Usuario responsavel = ComandaService.responsavelRetirada(operador, autorizador);
        // A senha nunca integra o recibo nem o hash; a permissao e conferida em cada tentativa.
        return executar("COMANDA_RETIRAR", venda, chave, operador.getRu(),
                Arrays.asList(operador.getRu(), responsavel.getRu(), numero, venda, itens, motivo),
                ComandaService.Retirada.class, () -> comandas.retirar(operador, autorizador, numero, itens, motivo, venda));
    }

    public record LancamentoRecibo(int numero, long vendaId) {}
    public record RecuperacaoLancamento(int numero, long vendaId, boolean executada, boolean cancelada) {}

    /** Confirma um recibo ou impede a chegada tardia da mesma chave. Nao lanca itens. */
    @Transactional
    public RecuperacaoLancamento recuperarLancamento(Usuario usuario, int numero, long vendaEsperada, String chaveBruta) {
        model.Comanda.validarNumero(numero);
        if (vendaEsperada < 0) throw new IllegalArgumentException("Venda observada invalida.");
        Long filial = ProdutoEstoqueService.FILIAL_PADRAO_ID;
        if (vendaEsperada > 0 && !filial.equals(filialDaVenda(vendaEsperada))) {
            throw new SecurityException("Venda fora da filial de comandas.");
        }
        String chave = validarChave(chaveBruta);
        String operacao = "COMANDA_LANCAR";
        var existente = registros.buscar(filial, operacao, chave);
        if (existente.isPresent()) {
            var registro = existente.get();
            if (!java.util.Objects.equals(registro.getOperadorRu(), usuario.getRu())) {
                throw new SecurityException("A tentativa pertence a outro operador.");
            }
            try {
                if (registro.estaCancelada()) {
                    var recibo = json.readValue(registro.getResultadoJson(), RecuperacaoLancamento.class);
                    if (recibo.numero() != numero || recibo.vendaId() != vendaEsperada)
                        throw new ConflitoIdempotenciaException("Identidade da tentativa diferente.");
                    return recibo;
                }
                if (!registro.estaConcluida() || registro.getResultadoJson() == null)
                    throw new ConflitoIdempotenciaException("Pedido ainda sem recibo. Consulte novamente.");
                var recibo = json.readValue(registro.getResultadoJson(), LancamentoRecibo.class);
                if (recibo.numero() != numero || (vendaEsperada > 0 && recibo.vendaId() != vendaEsperada))
                    throw new ConflitoIdempotenciaException("Identidade da tentativa diferente.");
                return new RecuperacaoLancamento(numero, recibo.vendaId(), true, false);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Recibo de lancamento invalido.", e);
            }
        }
        var recibo = new RecuperacaoLancamento(numero, vendaEsperada, false, true);
        var marcador = RegistroIdempotencia.iniciar(filial, operacao, chave, "RECUPERACAO_CANCELADA",
                vendaEsperada == 0 ? null : vendaEsperada);
        marcador.identificarOperador(usuario.getRu());
        marcador.cancelarSemExecucao(serializar(recibo));
        try {
            registros.salvarEFlush(marcador);
        } catch (DataIntegrityViolationException e) {
            throw new ConflitoIdempotenciaException("Outra tentativa registrou a chave. Consulte novamente.");
        }
        return recibo;
    }

    /**
     * A chave é reservada antes de abrir o cartão: inclusive o primeiro pedido
     * (que ainda não tem venda) é atômico e repetível. O recibo guarda somente
     * a identidade da venda, não uma cópia potencialmente grande da conta.
     */
    @Transactional
    public LancamentoRecibo lancar(Usuario usuario, int numero, List<ComandaService.ItemLancado> itens,
                                   String cliente, Long vendaEsperada, String chaveBruta) {
        if (vendaEsperada == null || vendaEsperada < 0) {
            throw new IllegalArgumentException("Informe a identidade observada da comanda.");
        }
        // Comandas hoje são abertas exclusivamente na filial padrão por VendaService.
        Long filial = ProdutoEstoqueService.FILIAL_PADRAO_ID;
        if (vendaEsperada > 0 && !filial.equals(filialDaVenda(vendaEsperada))) {
            throw new SecurityException("Venda fora da filial de comandas.");
        }
        String operacao = "COMANDA_LANCAR";
        String chave = validarChave(chaveBruta);
        String hash = hash(Arrays.asList(usuario.getRu(), numero, vendaEsperada, itens, model.Comanda.normalizarCliente(cliente)));
        var existente = registros.buscar(filial, operacao, chave);
        if (existente.isPresent()) {
            var registro = existente.get();
            if (!java.util.Objects.equals(registro.getOperadorRu(), usuario.getRu()) || !registro.mesmoPayload(hash)) {
                throw new ConflitoIdempotenciaException("Chave reutilizada com dados diferentes.");
            }
            if (!registro.estaConcluida() || registro.getResultadoJson() == null) {
                throw new ConflitoIdempotenciaException("Pedido ainda sem recibo. Reenvie a mesma tentativa.");
            }
            try {
                return json.readValue(registro.getResultadoJson(), LancamentoRecibo.class);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Recibo de lançamento inválido.", e);
            }
        }
        RegistroIdempotencia registro = RegistroIdempotencia.iniciar(filial, operacao, chave, hash,
                vendaEsperada == 0 ? null : vendaEsperada);
        registro.identificarOperador(usuario.getRu());
        try {
            registro = registros.salvarEFlush(registro);
        } catch (DataIntegrityViolationException e) {
            throw new ConflitoIdempotenciaException("Outra tentativa registrou a chave. Reenvie o mesmo pedido.");
        }
        var detalhe = comandas.lancar(usuario, numero, itens, cliente, vendaEsperada);
        var recibo = new LancamentoRecibo(numero, detalhe.vendaId());
        registro.concluirComResultado(recibo.vendaId(), serializar(recibo));
        registros.salvar(registro);
        return recibo;
    }

    private <T> T executar(String operacao, long venda, String chaveBruta, long operadorRu, Object payload,
                           Class<T> tipo, Supplier<T> acao) {
        String chave = validarChave(chaveBruta);
        Long filial = filialDaVenda(venda);
        String hash = hash(payload);
        var existente = registros.buscar(filial, operacao, chave);
        if (existente.isPresent()) {
            RegistroIdempotencia registro = existente.get();
            if (!registro.mesmoPayload(hash)) {
                throw new ConflitoIdempotenciaException("Chave reutilizada com dados diferentes.");
            }
            if (!registro.estaConcluida() || registro.getResultadoJson() == null) {
                throw new ErroNegocioException("COMANDA_EM_PROCESSAMENTO", "Operacao ainda sem recibo. Confira ou reenvie a mesma chave.");
            }
            try {
                return json.readValue(registro.getResultadoJson(), tipo);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Recibo de comanda invalido.", e);
            }
        }
        RegistroIdempotencia registro;
        try {
            registro = RegistroIdempotencia.iniciar(filial, operacao, chave, hash, venda);
            registro.identificarOperador(operadorRu);
            registro = registros.salvarEFlush(registro);
        } catch (DataIntegrityViolationException e) {
            throw new ConflitoIdempotenciaException("Outra tentativa registrou a chave. Reenvie a mesma requisicao.");
        }
        T resultado = acao.get();
        registro.concluirComResultado(venda, serializar(resultado));
        registros.salvar(registro);
        return resultado;
    }

    public record Recuperacao(boolean executada, boolean cancelada) {}

    /**
     * Resolve uma tentativa incerta sem repetir consumo ou exigir a senha gerencial.
     * Se a chave ainda nao existe, reserva um marcador terminal: uma requisicao
     * atrasada com a mesma chave nao pode executar depois da recuperacao.
     */
    @Transactional
    public Recuperacao recuperar(Usuario usuario, String tipo, long venda, String chaveBruta) {
        String operacao = switch (tipo == null ? "" : tipo) {
            case "transferir" -> "COMANDA_TRANSFERIR";
            case "retirar" -> "COMANDA_RETIRAR";
            default -> throw new IllegalArgumentException("Tipo de operacao invalido.");
        };
        String chave = validarChave(chaveBruta);
        Long filial = filialDaVenda(venda);
        var existente = registros.buscar(filial, operacao, chave);
        if (existente.isPresent()) {
            RegistroIdempotencia registro = existente.get();
            if (!java.util.Objects.equals(registro.getRecursoId(), venda)
                    || !java.util.Objects.equals(registro.getOperadorRu(), usuario.getRu())) {
                throw new SecurityException("A tentativa nao pertence a este operador e venda.");
            }
            if (!registro.estaConcluida() || registro.getResultadoJson() == null) {
                throw new ConflitoIdempotenciaException("Resultado ainda nao confirmado. Consulte novamente.");
            }
            boolean cancelada = registro.mesmoPayload("RECUPERACAO_CANCELADA");
            return new Recuperacao(!cancelada, cancelada);
        }
        RegistroIdempotencia marcador = RegistroIdempotencia.iniciar(filial, operacao, chave, "RECUPERACAO_CANCELADA", venda);
        marcador.identificarOperador(usuario.getRu());
        marcador.concluirComResultado(venda, "{\"cancelada\":true}");
        try {
            registros.salvarEFlush(marcador);
        } catch (DataIntegrityViolationException e) {
            throw new ConflitoIdempotenciaException("Outra tentativa registrou a chave. Consulte novamente.");
        }
        return new Recuperacao(false, true);
    }

    private String validarChave(String chave) {
        if (chave == null || chave.isBlank() || chave.trim().length() > 120) {
            throw new IllegalArgumentException("Idempotency-Key invalida.");
        }
        return chave.trim();
    }

    private Long filialDaVenda(long venda) {
        // Leitura escalar, sem carregar entidades antes do lock da mutacao.
        return jdbc.queryForList("select filial_id from vendas where id = ?", Long.class, venda)
                .stream().findFirst().orElseThrow(() -> new ErroNegocioException("VENDA_NAO_ENCONTRADA", "Venda nao encontrada."));
    }

    private String serializar(Object valor) {
        try {
            return json.writeValueAsString(valor);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Nao foi possivel registrar a operacao.", e);
        }
    }

    private String hash(Object payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(serializar(payload).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponivel.", e);
        }
    }
}
