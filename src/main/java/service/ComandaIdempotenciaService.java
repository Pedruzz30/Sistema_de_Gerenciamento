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
        return executar("COMANDA_TRANSFERIR", venda, chave, payload,
                ComandaService.Transferencia.class, () -> comandas.transferir(usuario, numero, venda, itens, vendaDestinoEsperada));
    }

    @Transactional
    public ComandaService.Retirada retirar(Usuario operador, Usuario autorizador, int numero, long venda,
                                           List<ComandaService.ItemRetirado> itens, String motivo, String chave) {
        Usuario responsavel = ComandaService.responsavelRetirada(operador, autorizador);
        // A senha nunca integra o recibo nem o hash; a permissao e conferida em cada tentativa.
        return executar("COMANDA_RETIRAR", venda, chave,
                Arrays.asList(operador.getRu(), responsavel.getRu(), numero, venda, itens, motivo),
                ComandaService.Retirada.class, () -> comandas.retirar(operador, autorizador, numero, itens, motivo, venda));
    }

    private <T> T executar(String operacao, long venda, String chaveBruta, Object payload,
                           Class<T> tipo, Supplier<T> acao) {
        if (chaveBruta == null || chaveBruta.isBlank() || chaveBruta.trim().length() > 120) {
            throw new IllegalArgumentException("Idempotency-Key invalida.");
        }
        String chave = chaveBruta.trim();
        // Leitura escalar: nao carrega uma entidade de venda antes do lock adquirido pelo servico.
        Long filial = jdbc.queryForList("select filial_id from vendas where id = ?", Long.class, venda)
                .stream().findFirst().orElseThrow(() -> new ErroNegocioException("VENDA_NAO_ENCONTRADA", "Venda nao encontrada."));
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
            registro = registros.salvarEFlush(RegistroIdempotencia.iniciar(filial, operacao, chave, hash, venda));
        } catch (DataIntegrityViolationException e) {
            throw new ConflitoIdempotenciaException("Outra tentativa registrou a chave. Reenvie a mesma requisicao.");
        }
        T resultado = acao.get();
        registro.concluirComResultado(venda, serializar(resultado));
        registros.salvar(registro);
        return resultado;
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
