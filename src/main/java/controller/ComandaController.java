package controller;

import model.Comanda;
import model.Permissao;
import model.Usuario;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import repository.UsuarioRepository;
import service.ComandaService;

import java.util.List;

/** Comandas do salão, usadas pelo PDV. Fica na área de caixa: vale para quem entrou por PIN. */
@RestController
@RequestMapping("/api/comandas")
public class ComandaController {

    private final ComandaService comandaService;
    private final UsuarioRepository usuarioRepository;
    private service.ComandaIdempotenciaService comandaIdempotenciaService;

    @org.springframework.beans.factory.annotation.Autowired
    public void setComandaIdempotenciaService(service.ComandaIdempotenciaService servico) {
        this.comandaIdempotenciaService = servico;
    }

    public ComandaController(ComandaService comandaService, UsuarioRepository usuarioRepository) {
        this.comandaService = comandaService;
        this.usuarioRepository = usuarioRepository;
    }

    @GetMapping("/{numero}/identidade")
    public ResponseEntity<ComandaService.Identidade> identidade(
            @PathVariable int numero,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        operador(ruHeader);
        return ResponseEntity.ok(comandaService.identidade(numero));
    }

    @GetMapping
    public ResponseEntity<List<ComandaService.Resumo>> abertas(
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        operador(ruHeader);
        return ResponseEntity.ok(comandaService.listarAbertas());
    }

    @GetMapping("/historico")
    public ResponseEntity<ComandaService.PaginaHistorico> historico(
            @org.springframework.web.bind.annotation.RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate inicio,
            @org.springframework.web.bind.annotation.RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate fim,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Integer numero,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Comanda.Status status,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "0") int pagina,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        Usuario usuario = operador(ruHeader);
        ControllerUtils.requirePermission(usuario, Permissao.VER_FINANCAS, "Historico de comandas exige permissao financeira.");
        return ResponseEntity.ok(comandaService.historico(inicio, fim, numero, status, pagina));
    }

    @GetMapping("/{numero}")
    public ResponseEntity<ComandaService.Detalhe> detalhe(@PathVariable int numero,
                                                         @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        operador(ruHeader);
        return ResponseEntity.ok(comandaService.detalhar(numero));
    }

    /** O pedido do atendente, lançado de uma vez (usado pelo celular). */
    @PostMapping("/{numero}/lancar")
    public ResponseEntity<?> lancar(
            @PathVariable int numero,
            @org.springframework.web.bind.annotation.RequestBody LancarRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String chave,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        Usuario usuario = operador(ruHeader);
        List<ComandaService.ItemLancado> itens = request == null || request.itens() == null ? List.of()
                : request.itens().stream()
                .map(i -> i == null || i.variacaoId() == null ? null : new ComandaService.ItemLancado(i.variacaoId(), i.quantidade())).toList();
        if (chave != null) {
            if (request == null) throw new IllegalArgumentException("Informe o pedido.");
            return ResponseEntity.ok(comandaIdempotenciaService.lancar(usuario, numero, itens,
                    request.cliente(), request.vendaEsperada(), chave));
        }
        return ResponseEntity.ok(comandaService.lancar(usuario, numero, itens, request == null ? null : request.cliente(), request == null ? null : request.vendaEsperada()));
    }

    public record RecuperarLancamentoRequest(Long vendaEsperada) {}

    @PostMapping("/{numero}/recuperar-lancamento")
    public ResponseEntity<service.ComandaIdempotenciaService.RecuperacaoLancamento> recuperarLancamento(
            @PathVariable int numero,
            @org.springframework.web.bind.annotation.RequestBody RecuperarLancamentoRequest request,
            @RequestHeader("Idempotency-Key") String chave,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        if (request == null || request.vendaEsperada() == null) throw new IllegalArgumentException("Informe a venda observada.");
        return ResponseEntity.ok(comandaIdempotenciaService.recuperarLancamento(operador(ruHeader),
                numero, request.vendaEsperada(), chave));
    }

    /** O caixa guardou a comanda: o que é da cozinha e ainda não foi, vai agora. */
    @PostMapping("/{numero}/cozinha")
    public ResponseEntity<java.util.Map<String, Boolean>> cozinha(@PathVariable int numero,
                                                                  @org.springframework.web.bind.annotation.RequestParam(required = false) Long vendaEsperada,
                                                                  @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        return ResponseEntity.ok(java.util.Map.of("enviado", comandaService.enviarCozinha(operador(ruHeader), numero, vendaEsperada)));
    }

    public record ItemLancarRequest(Long variacaoId, java.math.BigDecimal quantidade) {}

    public record LancarRequest(List<ItemLancarRequest> itens, String cliente, Long vendaEsperada) {
        public LancarRequest(List<ItemLancarRequest> itens, String cliente) { this(itens, cliente, null); }
    }

    /** Abre (ou retoma) pelo número. O nome do cliente é opcional; em branco, fica o que já estava. */
    @PostMapping("/{numero}/abrir")
    public ResponseEntity<ComandaResponse> abrir(@PathVariable int numero,
                                                 @org.springframework.web.bind.annotation.RequestBody(required = false) ClienteRequest request,
                                                 @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        Comanda comanda = comandaService.abrirOuRetomar(operador(ruHeader), numero, request == null ? null : request.cliente(),
                request == null ? null : request.vendaEsperada());
        return ResponseEntity.ok(ComandaResponse.from(comanda));
    }

    /** Anota, corrige ou apaga (em branco) o nome do cliente da comanda aberta. */
    @org.springframework.web.bind.annotation.PutMapping("/{numero}/cliente")
    public ResponseEntity<ComandaResponse> cliente(@PathVariable int numero,
                                                   @org.springframework.web.bind.annotation.RequestBody(required = false) ClienteRequest request,
                                                   @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        Comanda comanda = comandaService.definirCliente(operador(ruHeader), numero, request == null ? null : request.cliente(), request == null ? null : request.vendaEsperada());
        return ResponseEntity.ok(ComandaResponse.from(comanda));
    }

    public record ClienteRequest(String cliente, Long vendaEsperada) {
        public ClienteRequest(String cliente) { this(cliente, null); }
    }

    /** Passa itens de outra comanda (ou do balcão) para esta. Sem itens na origem, ela fecha. */
    @PostMapping("/{numero}/transferir")
    public ResponseEntity<ComandaService.Transferencia> transferir(
            @PathVariable int numero,
            @org.springframework.web.bind.annotation.RequestBody TransferirRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String chave,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        Usuario usuario = operador(ruHeader);
        if (request == null || request.vendaOrigemId() == null) {
            throw new IllegalArgumentException("Informe de onde vêm os itens.");
        }
        List<ComandaService.ItemTransferido> itens = request.itens() == null ? List.of()
                : request.itens().stream().map(i -> i == null ? null : new ComandaService.ItemTransferido(i.itemId(), i.quantidade(), i.quantidadeEsperada())).toList();
        if (chave != null) {
            return ResponseEntity.ok(comandaIdempotenciaService.transferir(usuario, numero, request.vendaOrigemId(), itens, chave, request.vendaDestinoEsperada()));
        }
        return ResponseEntity.ok(comandaService.transferir(usuario, numero, request.vendaOrigemId(), itens, request.vendaDestinoEsperada()));
    }

    public record ItemTransferirRequest(long itemId, java.math.BigDecimal quantidade, java.math.BigDecimal quantidadeEsperada) {
        public ItemTransferirRequest(long itemId, java.math.BigDecimal quantidade) {
            this(itemId, quantidade, null);
        }
    }

    private service.AutenticacaoService autenticacaoService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAutenticacaoService(service.AutenticacaoService autenticacaoService) {
        this.autenticacaoService = autenticacaoService;
    }

    /** Tira itens já lançados. Quem não cuida do financeiro precisa do login do gerente no pedido. */
    @PostMapping("/{numero}/retirar")
    public ResponseEntity<ComandaService.Retirada> retirar(
            @PathVariable int numero,
            @org.springframework.web.bind.annotation.RequestBody RetirarRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String chave,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        Usuario usuario = operador(ruHeader);
        if (request == null) {
            throw new IllegalArgumentException("Escolha o que tirar.");
        }
        List<ComandaService.ItemRetirado> itens = request.itens() == null ? List.of()
                : request.itens().stream().map(i -> i == null ? null : new ComandaService.ItemRetirado(i.itemId(), i.quantidade(), i.quantidadeEsperada())).toList();
        Usuario autorizador = resolverAutorizador(request.autorizacao());
        if (chave != null) {
            if (request.vendaOrigemId() == null) {
                throw new IllegalArgumentException("Informe a venda original da retirada.");
            }
            return ResponseEntity.ok(comandaIdempotenciaService.retirar(usuario, autorizador, numero,
                    request.vendaOrigemId(), itens, request.motivo(), chave));
        }
        return ResponseEntity.ok(comandaService.retirar(usuario, autorizador,
                numero, itens, request.motivo(), request.vendaOrigemId()));
    }

    public record RetirarRequest(List<ItemTransferirRequest> itens, String motivo,
                                 CaixaController.AutorizacaoRequest autorizacao, Long vendaOrigemId) {}

    private Usuario resolverAutorizador(CaixaController.AutorizacaoRequest autorizacao) {
        if (autorizacao == null || autorizacao.nome() == null || autorizacao.nome().isBlank()
                || autorizacao.senha() == null || autorizacao.senha().isBlank()) {
            return null;
        }
        if (autenticacaoService == null) {
            throw new SecurityException("Autorizacao de gerente indisponivel.");
        }
        return autenticacaoService.conferirCredenciais(
                        autorizacao.nome().trim(),
                        autorizacao.sobrenome() == null ? "" : autorizacao.sobrenome().trim(),
                        autorizacao.senha())
                .orElseThrow(() -> new SecurityException("Login do gerente invalido."));
    }

    public record TransferirRequest(Long vendaOrigemId, List<ItemTransferirRequest> itens, Long vendaDestinoEsperada) {}

    @PostMapping("/recuperar-operacao")
    public ResponseEntity<service.ComandaIdempotenciaService.Recuperacao> recuperarOperacao(
            @org.springframework.web.bind.annotation.RequestBody RecuperarRequest request,
            @RequestHeader("Idempotency-Key") String chave,
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        if (request == null || request.vendaOrigemId() == null) {
            throw new IllegalArgumentException("Informe a venda original.");
        }
        return ResponseEntity.ok(comandaIdempotenciaService.recuperar(operador(ruHeader),
                request.tipo(), request.vendaOrigemId(), chave));
    }

    public record RecuperarRequest(String tipo, Long vendaOrigemId) {}

    @DeleteMapping("/{numero}")
    public ResponseEntity<Void> excluirVazia(@PathVariable int numero,
                                             @org.springframework.web.bind.annotation.RequestParam(required = false) Long vendaEsperada,
                                             @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        comandaService.cancelarVazia(operador(ruHeader), numero, vendaEsperada);
        return ResponseEntity.noContent().build();
    }

    private Usuario operador(String ruHeader) {
        return ControllerUtils.resolveUserAndRequirePermission(
                ruHeader, usuarioRepository, Permissao.VER_VENDAS,
                "Voce nao tem permissao para usar comandas.");
    }

    public record ComandaResponse(int numero, long vendaId, String status, String abertaEm, String cliente) {
        static ComandaResponse from(Comanda c) {
            return new ComandaResponse(c.getNumero(), c.getVendaId(), c.getStatus().name(), c.getAbertaEm().toString(), c.getCliente());
        }
    }
}
