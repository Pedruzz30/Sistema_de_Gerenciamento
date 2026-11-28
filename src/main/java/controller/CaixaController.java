package controller;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import model.Caixa;
import model.FechamentoCaixa;
import model.MovimentacaoCaixa;
import model.Permissao;
import model.TipoMovimentacaoCaixa;
import model.Usuario;
import repository.CaixaRepository;
import repository.UsuarioRepository;
import service.CaixaService;
import service.VendaItemInput;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Atende as operações de caixa e as consultas de sessões, movimentações e indicadores. */
@RestController
@RequestMapping("/api/caixas")
public class CaixaController {

    private final CaixaService caixaService;
    private final CaixaRepository caixaRepository;
    private final UsuarioRepository usuarioRepository;
    private final service.AutenticacaoService autenticacaoService;
    private service.BackupService backupService;
    private repository.VendaRepository vendaRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVendaRepository(repository.VendaRepository vendaRepository) {
        this.vendaRepository = vendaRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBackupService(service.BackupService backupService) {
        this.backupService = backupService;
    }

    private service.ComandaService comandaService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setComandaService(service.ComandaService comandaService) {
        this.comandaService = comandaService;
    }

    public CaixaController(CaixaService caixaService,
                           CaixaRepository caixaRepository,
                           UsuarioRepository usuarioRepository,
                           service.AutenticacaoService autenticacaoService) {
        this.autenticacaoService = autenticacaoService;
        this.caixaService = caixaService;
        this.caixaRepository = caixaRepository;
        this.usuarioRepository = usuarioRepository;
    }

    @GetMapping
    public ResponseEntity<List<CaixaResponse>> listarCaixas(
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar caixas.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        List<CaixaResponse> lista = caixaRepository.listarTodos().stream()
                .map(CaixaResponse::from)
                .toList();
        return ResponseEntity.ok(lista);
    }

    @GetMapping("/metricas")
    public ResponseEntity<?> metricas(
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar metricas de caixa.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );

        List<Caixa> todos = caixaRepository.listarTodos();

BigDecimal totalVendas = todos.stream()
        .map(c -> c.calcularTotalVendas())
        .reduce(BigDecimal.ZERO, (a, b) -> a.add(b))
        .setScale(2, RoundingMode.HALF_UP);

long caixasAbertos = todos.stream()
        .filter(c -> c.getStatus() == Caixa.Status.ABERTO)
        .count();

long totalMovimentacoesVenda = contarVendas(todos.stream()
        .flatMap(c -> c.getMovimentacoes().stream())
        .filter(m -> m.getTipo() == TipoMovimentacaoCaixa.VENDA)
        .toList());

BigDecimal ticketMedio = totalMovimentacoesVenda > 0
        ? totalVendas.divide(
                BigDecimal.valueOf(totalMovimentacoesVenda),
                2,
                RoundingMode.HALF_UP
        )
        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

return ResponseEntity.ok(new MetricasResponse(
        totalVendas,
        caixasAbertos,
        totalMovimentacoesVenda,
        ticketMedio
));
}

    @GetMapping("/metricas/hoje")
    public ResponseEntity<MetricasResponse> metricasHoje(
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader, usuarioRepository,
                "Voce nao tem permissao para visualizar metricas de caixa.",
                Permissao.VER_VENDAS, Permissao.VER_FINANCAS
        );
        return ResponseEntity.ok(calcularMetricasDia(caixaRepository.listarTodos(), LocalDate.now()));
    }

    static MetricasResponse calcularMetricasDia(List<Caixa> caixas, LocalDate dia) {
    List<MovimentacaoCaixa> doDia = caixas.stream()
            .flatMap(c -> c.getMovimentacoes().stream())
            .filter(m -> m.getDataHora() != null
                    && dia.equals(m.getDataHora().toLocalDate()))
            .toList();

    List<MovimentacaoCaixa> vendas = doDia.stream()
            .filter(m -> m.getTipo() == TipoMovimentacaoCaixa.VENDA)
            .toList();

    BigDecimal estornos = doDia.stream()
            .filter(m -> m.getTipo() == TipoMovimentacaoCaixa.ESTORNO_VENDA)
            .map(m -> m.getValor())
            .reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

    BigDecimal total = vendas.stream()
            .map(m -> m.getValor())
            .reduce(BigDecimal.ZERO, (a, b) -> a.add(b))
            .subtract(estornos)
            .setScale(2, RoundingMode.HALF_UP);

    long abertos = caixas.stream()
            .filter(c -> c.getStatus() == Caixa.Status.ABERTO)
            .count();

    long quantidade = contarVendas(vendas);

    BigDecimal ticket = quantidade == 0
            ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
            : total.divide(
                    BigDecimal.valueOf(quantidade),
                    2,
                    RoundingMode.HALF_UP
            );

    return new MetricasResponse(total, abertos, quantidade, ticket);
}

    /**
 * Uma venda do PDV paga em duas formas gera duas movimentações; ela conta
 * como uma venda só. Movimentações sem venda de origem contam uma a uma.
 */

static long contarVendas(List<MovimentacaoCaixa> vendas) {
    long semVenda = vendas.stream()
            .filter(m -> m.getVendaId() == null || m.getVendaId() <= 0)
            .count();

    long comVenda = vendas.stream()
            .map(m -> m.getVendaId())
            .filter(id -> id != null && id > 0)
            .distinct()
            .count();

    return semVenda + comVenda;
}

    @GetMapping("/{numero}")
    public ResponseEntity<?> buscarCaixaPorNumero(@PathVariable int numero,
                                                  @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar caixas.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        try {
            Caixa caixa = caixaService.buscarCaixaAberto(numero);
            return ResponseEntity.ok(CaixaResponse.from(caixa));
        } catch (IllegalStateException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/{numero}/movimentacoes")
    public ResponseEntity<?> listarMovimentacoesDoCaixa(@PathVariable int numero,
                                                        @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar movimentacoes de caixa.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        try {
            Caixa caixa = caixaService.buscarCaixaAberto(numero);
            List<MovimentacaoCaixaResponse> movs = caixa.getMovimentacoes().stream()
                    .map(movimentacao -> MovimentacaoCaixaResponse.from(caixa.getId(), caixa.getNumeroCaixa(), movimentacao))
                    .toList();
            return ResponseEntity.ok(movs);
        } catch (IllegalStateException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/sessoes/{caixaId}")
    public ResponseEntity<?> buscarCaixaPorId(@PathVariable long caixaId,
                                              @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar caixas.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        try {
            Caixa caixa = caixaService.buscarCaixaPorId(caixaId);
            return ResponseEntity.ok(CaixaResponse.from(caixa));
        } catch (IllegalStateException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Consulta os movimentos de uma sessão, em vez de usar apenas o número do caixa. */
    @GetMapping("/sessoes/{caixaId}/movimentacoes")
    public ResponseEntity<?> listarMovimentacoesDoCaixaPorId(@PathVariable long caixaId,
                                                             @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar movimentacoes de caixa.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        try {
            Caixa caixa = caixaService.buscarCaixaPorId(caixaId);
            List<MovimentacaoCaixaResponse> movs = caixaService.listarMovimentacoesPorCaixaId(caixaId).stream()
                    .map(movimentacao -> MovimentacaoCaixaResponse.from(caixa.getId(), caixa.getNumeroCaixa(), movimentacao))
                    .toList();
            return ResponseEntity.ok(movs);
        } catch (IllegalStateException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Quanto cada pessoa vendeu, cancelou, deu de desconto e tirou da gaveta nesta sessão. */
    @GetMapping("/sessoes/{caixaId}/resumo-operadores")
    public ResponseEntity<?> resumoPorOperador(@PathVariable long caixaId,
                                               @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar movimentacoes de caixa.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        try {
    List<model.MovimentacaoCaixa> movimentacoes =
            caixaService.listarMovimentacoesPorCaixaId(caixaId);

    Map<Long, BigDecimal> descontos = new java.util.HashMap<>();

    if (vendaRepository != null) {
        movimentacoes.stream()
                .filter(m -> m.getTipo() == model.TipoMovimentacaoCaixa.VENDA
                        && m.getVendaId() != null)
                .map(m -> m.getVendaId())
                .distinct()
                .forEach(id -> vendaRepository.buscarPorId(id).ifPresent(
                        venda -> descontos.put(id, venda.getDescontoTotal())));
    }

    return ResponseEntity.ok(
            service.ResumoOperadoresCaixa.calcular(movimentacoes, descontos));

} catch (IllegalStateException e) {
    return ResponseEntity.notFound().build();
}
                                               }

    @GetMapping("/sessoes/{caixaId}/historico")
    public ResponseEntity<?> listarHistoricoPorCaixaId(@PathVariable long caixaId,
                                                       @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequireAnyPermission(
                ruHeader,
                usuarioRepository,
                "Voce nao tem permissao para visualizar historico de caixas.",
                Permissao.VER_VENDAS,
                Permissao.VER_FINANCAS
        );
        try {
            List<CaixaResponse> historico = caixaService.buscarHistoricoPorCaixaId(caixaId).stream()
                    .map(CaixaResponse::from)
                    .toList();
            return ResponseEntity.ok(historico);
        } catch (IllegalStateException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/abrir")
    public ResponseEntity<?> abrirCaixa(@RequestBody AbrirCaixaRequest request,
                                        @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        if (request.numeroCaixa() <= 0) {
            return ResponseEntity.badRequest().body(new ErroResponse("Numero do caixa invalido."));
        }
        if (request.saldoInicial() < 0) {
            return ResponseEntity.badRequest().body(new ErroResponse("Saldo inicial nao pode ser negativo."));
        }
        try {
            Usuario ator = ControllerUtils.resolveUser(ruHeader, usuarioRepository);
            Caixa caixa = caixaService.abrirCaixa(ator, request.numeroCaixa(), request.saldoInicial());
            return ResponseEntity.ok(CaixaResponse.from(caixa));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(new ErroResponse(e.getMessage()));
        }
    }

    @PostMapping("/venda")
    public ResponseEntity<?> registrarVenda(@RequestBody MovimentacaoRequest request,
                                            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ResponseEntity<?> erro = validarMovimentacao(request);
        if (erro != null) return erro;
        try {
            Usuario ator = ControllerUtils.resolveUser(ruHeader, usuarioRepository);
            List<VendaItemInput> itens = request.itens() == null
                    ? List.of()
                    : request.itens().stream()
                    .map(item -> new VendaItemInput(item.produtoId(), item.itemCardapioId(), item.quantidade()))
                    .toList();
            caixaService.registrarVenda(
                    ator,
                    request.numeroCaixa(),
                    BigDecimal.valueOf(request.valor()),
                    request.descricao(),
                    itens,
                    model.FormaPagamento.parse(request.formaPagamento()),
                    resolverAutorizador(request.autorizacao())
            );
            Caixa caixa = caixaService.buscarCaixaAberto(request.numeroCaixa());
            return ResponseEntity.ok(CaixaResponse.from(caixa));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(new ErroResponse(e.getMessage()));
        }
    }

    @PostMapping("/sangria")
    public ResponseEntity<?> registrarSangria(@RequestBody MovimentacaoRequest request,
                                              @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ResponseEntity<?> erro = validarMovimentacao(request);
        if (erro != null) return erro;
        try {
            Usuario ator = ControllerUtils.resolveUser(ruHeader, usuarioRepository);
            caixaService.registrarSangria(ator, request.numeroCaixa(), request.valor(), request.descricao(),
                    resolverAutorizador(request.autorizacao()));
            Caixa caixa = caixaService.buscarCaixaAberto(request.numeroCaixa());
            return ResponseEntity.ok(CaixaResponse.from(caixa));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(new ErroResponse(e.getMessage()));
        }
    }

    @PostMapping("/suprimento")
    public ResponseEntity<?> registrarSuprimento(@RequestBody MovimentacaoRequest request,
                                                 @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ResponseEntity<?> erro = validarMovimentacao(request);
        if (erro != null) return erro;
        try {
            Usuario ator = ControllerUtils.resolveUser(ruHeader, usuarioRepository);
            caixaService.registrarSuprimento(ator, request.numeroCaixa(), request.valor(), request.descricao(),
                    resolverAutorizador(request.autorizacao()));
            Caixa caixa = caixaService.buscarCaixaAberto(request.numeroCaixa());
            return ResponseEntity.ok(CaixaResponse.from(caixa));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(new ErroResponse(e.getMessage()));
        }
    }

    @PostMapping("/encerrar")
    public ResponseEntity<?> encerrarCaixa(@RequestBody EncerrarCaixaRequest request,
                                           @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        if (request.numeroCaixa() <= 0) {
            return ResponseEntity.badRequest().body(new ErroResponse("Numero do caixa invalido."));
        }
        if (request.valorContado() == null) {
            return ResponseEntity.badRequest().body(new ErroResponse("Valor contado e obrigatorio."));
        }
        if (request.valorContado().compareTo(BigDecimal.ZERO) < 0) {
            return ResponseEntity.badRequest().body(new ErroResponse("Valor contado nao pode ser negativo."));
        }
        try {
            Usuario ator = ControllerUtils.resolveUser(ruHeader, usuarioRepository);
            // Comanda aberta é cliente que ainda não pagou: avisa antes de fechar o dia.
            List<service.ComandaService.Resumo> abertas = comandaService == null ? List.of()
                    : comandaService.listarAbertas().stream().filter(c -> c.itens().signum() > 0).toList();
            if (!abertas.isEmpty() && !Boolean.TRUE.equals(request.deixarComandasAbertas())) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ComandasAbertasResponse(service.ComandaService.avisoComandasAbertas(abertas), abertas));
            }
            FechamentoCaixa fechamento = caixaService.encerrarCaixa(
                    ator,
                    request.numeroCaixa(),
                    request.valorContado(),
                    request.observacao(),
                    resolverAutorizador(request.autorizacao())
            );
            if (!abertas.isEmpty()) comandaService.registrarEncerramentoComAbertas(ator, request.numeroCaixa(), abertas);
            if (backupService != null) backupService.executarEmSegundoPlano("fechamento de caixa");
            return ResponseEntity.ok(FechamentoResponse.from(fechamento));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(new ErroResponse(e.getMessage()));
        }
    }

    @GetMapping("/consolidado")
    public ResponseEntity<?> consolidadoDia(
            @RequestHeader(value = "X-User-RU", required = false) String ruHeader) {
        ControllerUtils.resolveUserAndRequirePermission(
                ruHeader,
                usuarioRepository,
                Permissao.VER_FINANCAS,
                "Voce nao tem permissao para acessar o consolidado diario."
        );
        String resumo = caixaService.consolidarDia(LocalDate.now());
        return ResponseEntity.ok(new ConsolidadoResponse(LocalDate.now().toString(), resumo));
    }

    private ResponseEntity<?> validarMovimentacao(MovimentacaoRequest request) {
        if (request.numeroCaixa() <= 0) {
            return ResponseEntity.badRequest().body(new ErroResponse("Numero do caixa invalido."));
        }
        boolean possuiItens = request.itens() != null && !request.itens().isEmpty();
        if (!possuiItens && request.valor() <= 0) {
            return ResponseEntity.badRequest().body(new ErroResponse("Valor deve ser maior que zero."));
        }
        if (possuiItens) {
            boolean itemInvalido = request.itens().stream()
                    .anyMatch(item -> item == null || !item.possuiReferenciaValida());
            if (itemInvalido) {
                return ResponseEntity.badRequest().body(new ErroResponse(
                        "Itens da venda devem informar produtoId ou itemCardapioId com quantidade positiva."
                ));
            }
        }
        return null;
    }

    public record AbrirCaixaRequest(int numeroCaixa, double saldoInicial) {}

    /**
     * @param formaPagamento só para venda pela rota antiga (padrão: DINHEIRO)
     * @param autorizacao    login de um gerente que autoriza na hora a
     *                       operação (sangria, suprimento, venda sem itens)
     */
    public record MovimentacaoRequest(
            int numeroCaixa,
            double valor,
            String descricao,
            List<ItemVendaRequest> itens,
            String formaPagamento,
            AutorizacaoRequest autorizacao
    ) {
        public MovimentacaoRequest(int numeroCaixa, double valor, String descricao, List<ItemVendaRequest> itens) {
            this(numeroCaixa, valor, descricao, itens, null, null);
        }
    }

    /** Login do gerente que autoriza a operação sem trocar o operador logado. */
    public record AutorizacaoRequest(String nome, String sobrenome, String senha) {}

    public record ItemVendaRequest(Integer produtoId, Integer itemCardapioId, int quantidade) {
        boolean possuiReferenciaValida() {
            boolean possuiProduto = produtoId != null && produtoId > 0;
            boolean possuiItemCardapio = itemCardapioId != null && itemCardapioId > 0;
            return quantidade > 0 && possuiProduto != possuiItemCardapio;
        }
    }

    public record EncerrarCaixaRequest(
            int numeroCaixa,
            BigDecimal valorContado,
            String observacao,
            AutorizacaoRequest autorizacao,
            Boolean deixarComandasAbertas
    ) {
        public EncerrarCaixaRequest(int numeroCaixa, BigDecimal valorContado, String observacao) {
            this(numeroCaixa, valorContado, observacao, null, null);
        }

        public EncerrarCaixaRequest(int numeroCaixa, BigDecimal valorContado, String observacao, AutorizacaoRequest autorizacao) {
            this(numeroCaixa, valorContado, observacao, autorizacao, null);
        }
    }

    public record ComandasAbertasResponse(String erro, List<service.ComandaService.Resumo> comandasAbertas) {}

    public record CaixaResponse(
            long caixaId,
            long id,
            int numeroCaixa,
            String status,
            BigDecimal saldoInicial,
            BigDecimal saldoAtual,
            BigDecimal totalVendas,
            BigDecimal totalEntradas,
            BigDecimal totalSaidas,
            String nomeOperador,
            String dataAbertura,
            String dataEncerramento,
            BigDecimal dinheiroNaGaveta,
            Map<String, BigDecimal> vendasPorForma,
            long quantidadeVendas,
            BigDecimal ticketMedio
    ) {
        public static CaixaResponse from(Caixa c) {
            Map<String, BigDecimal> porForma = new LinkedHashMap<>();
            c.calcularVendasPorForma().forEach((forma, valor) -> porForma.put(forma.name(), valor));
            long quantidade = contarVendas(c.getMovimentacoes().stream()
                    .filter(m -> m.getTipo() == TipoMovimentacaoCaixa.VENDA)
                    .toList());
            BigDecimal totalVendas = c.calcularTotalVendas();
            BigDecimal ticket = quantidade == 0
                    ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                    : totalVendas.divide(BigDecimal.valueOf(quantidade), 2, RoundingMode.HALF_UP);
            return new CaixaResponse(
                    c.getId(),
                    c.getId(),
                    c.getNumeroCaixa(),
                    c.getStatus().name(),
                    c.getSaldoInicial(),
                    c.getSaldoAtual(),
                    c.calcularTotalVendas(),
                    c.calcularTotalEntradas(),
                    c.calcularTotalSaidas(),
                    c.getOperadorAtual() != null ? c.getOperadorAtual().getNomeCompleto() : null,
                    c.getDataAbertura() != null ? c.getDataAbertura().toString() : null,
                    c.getDataEncerramento() != null ? c.getDataEncerramento().toString() : null,
                    c.getSaldoAtual(),
                    porForma,
                    quantidade,
                    ticket
            );
        }
    }

    public record MovimentacaoCaixaResponse(
            long caixaId,
            int numeroCaixa,
            long id,
            String tipo,
            BigDecimal valor,
            String descricao,
            String dataHora,
            String operador,
            String formaPagamento,
            Long vendaId
    ) {
        public static MovimentacaoCaixaResponse from(long caixaId, int numeroCaixa, MovimentacaoCaixa m) {
            return new MovimentacaoCaixaResponse(
                    caixaId,
                    numeroCaixa,
                    m.getId(),
                    m.getTipo().name(),
                    m.getValor(),
                    m.getDescricao(),
                    m.getDataHora().toString(),
                    m.getOperador() != null ? m.getOperador().getNomeCompleto() : null,
                    m.getFormaPagamento() != null ? m.getFormaPagamento().name() : null,
                    m.getVendaId()
            );
        }
    }

    public record FechamentoResponse(
            long caixaId,
            int numeroCaixa,
            String data,
            String timestamp,
            BigDecimal saldoInicial,
            BigDecimal totalEntradas,
            BigDecimal totalSaidas,
            BigDecimal totalVendas,
            BigDecimal saldoFinal,
            BigDecimal valorSistema,
            BigDecimal valorContado,
            BigDecimal divergencia,
            int quantidadeMovimentacoes,
            String nomeOperador,
            String abertoPor,
            String fechadoPor,
            String observacao
    ) {
        public static FechamentoResponse from(FechamentoCaixa f) {
            return new FechamentoResponse(
                    f.getCaixaId(),
                    f.getNumeroCaixa(),
                    f.getData().toString(),
                    f.getTimestamp().toString(),
                    f.getSaldoInicial(),
                    f.getTotalEntradas(),
                    f.getTotalSaidas(),
                    f.getTotalVendas(),
                    f.getSaldoFinal(),
                    f.getValorSistema(),
                    f.getValorContado(),
                    f.getDivergencia(),
                    f.getQuantidadeMovimentacoes(),
                    f.getNomeOperador(),
                    f.getAbertoPor(),
                    f.getFechadoPor(),
                    f.getObservacao()
            );
        }
    }

    public record MetricasResponse(
            BigDecimal totalVendas,
            long caixasAbertos,
            long totalMovimentacoesVenda,
            BigDecimal ticketMedio
    ) {}

    public record ConsolidadoResponse(String data, String resumo) {}

    public record ErroResponse(String erro) {}

    /**
     * Gerente que autoriza a operação na hora. Login inválido é recusado com
     * mensagem clara; o operador logado continua o mesmo.
     */
    private Usuario resolverAutorizador(AutorizacaoRequest autorizacao) {
        if (autorizacao == null
                || autorizacao.nome() == null || autorizacao.nome().isBlank()
                || autorizacao.senha() == null || autorizacao.senha().isBlank()) {
            return null;
        }
        return autenticacaoService.conferirCredenciais(
                        autorizacao.nome().trim(),
                        autorizacao.sobrenome() == null ? "" : autorizacao.sobrenome().trim(),
                        autorizacao.senha())
                .orElseThrow(() -> new SecurityException("Login do gerente invalido."));
    }
}
