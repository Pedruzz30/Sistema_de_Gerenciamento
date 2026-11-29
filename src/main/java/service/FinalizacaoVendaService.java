package service;

import model.EstoqueProduto;
import model.LogAcao;
import model.MovimentoEstoque;
import model.Permissao;
import model.Produto;
import model.RegistroIdempotencia;
import model.TipoMovimentoEstoque;
import model.Usuario;
import model.Venda;
import model.VendaItem;
import model.VendaItemConsumo;
import model.VendaItemModificador;
import model.VendaItemModificadorImpacto;
import model.VendaItemParte;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import repository.EstoqueProdutoRepository;
import repository.LogRepository;
import repository.MovimentoEstoqueRepository;
import repository.RegistroIdempotenciaRepository;
import repository.VendaItemConsumoRepository;
import repository.VendaItemModificadorImpactoRepository;
import repository.VendaItemRepository;
import repository.VendaItemParteRepository;
import repository.VendaRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Objects;

/** Confirma vendas, calcula seus custos, baixa o estoque e registra os pagamentos. */
@Transactional(readOnly = true)
public class FinalizacaoVendaService {

    private static final Logger LOGGER = LoggerFactory.getLogger(FinalizacaoVendaService.class);
    private static final String OPERACAO_FINALIZAR_VENDA = "FINALIZAR_VENDA";
    private static final String RECUPERACAO_CANCELADA = "RECUPERACAO_CANCELADA";
    private static final int ESCALA_DINHEIRO = 4;

    private final VendaRepository vendaRepository;
    private final VendaItemRepository vendaItemRepository;
    private final VendaItemConsumoRepository consumoRepository;
    private final EstoqueProdutoRepository estoqueProdutoRepository;
    private final MovimentoEstoqueRepository movimentoRepository;
    private final RegistroIdempotenciaRepository idempotenciaRepository;
    private final VendaItemModificadorImpactoRepository modificadorImpactoRepository;
    private final VendaItemParteRepository vendaItemParteRepository;
    private final MontagemComposicaoVendaService montagemService;
    private final CalculadoraCustoVendaService calculadoraCusto;
    private final IntegracaoCaixaLegadoService integracaoCaixaLegadoService;
    private final LogRepository logRepository;

    public FinalizacaoVendaService(VendaRepository vendaRepository,
                                   VendaItemRepository vendaItemRepository,
                                   VendaItemConsumoRepository consumoRepository,
                                   EstoqueProdutoRepository estoqueProdutoRepository,
                                   MovimentoEstoqueRepository movimentoRepository,
                                   RegistroIdempotenciaRepository idempotenciaRepository,
                                   VendaItemModificadorImpactoRepository modificadorImpactoRepository,
                                   VendaItemParteRepository vendaItemParteRepository,
                                   MontagemComposicaoVendaService montagemService,
                                   CalculadoraCustoVendaService calculadoraCusto,
                                   IntegracaoCaixaLegadoService integracaoCaixaLegadoService,
                                   LogRepository logRepository) {
        this.vendaRepository = vendaRepository;
        this.vendaItemRepository = vendaItemRepository;
        this.consumoRepository = consumoRepository;
        this.estoqueProdutoRepository = estoqueProdutoRepository;
        this.movimentoRepository = movimentoRepository;
        this.idempotenciaRepository = idempotenciaRepository;
        this.modificadorImpactoRepository = modificadorImpactoRepository;
        this.vendaItemParteRepository = vendaItemParteRepository;
        this.montagemService = montagemService;
        this.calculadoraCusto = calculadoraCusto;
        this.integracaoCaixaLegadoService = integracaoCaixaLegadoService;
        this.logRepository = logRepository;
    }

    /** Saldo único: espelha o saldo decimal na coluna legada (nulo em testes antigos). */
    private SincronizadorEstoque sincronizadorEstoque;
    private ComandaService comandaService;

    /** Configurado no AppConfig; participa da mesma transação da venda. */
    public void setComandaService(ComandaService comandaService) {
        this.comandaService = Objects.requireNonNull(comandaService, "comandaService");
    }

    private void fecharComandaPaga(Usuario usuario, long vendaId) {
        if (comandaService != null) {
            comandaService.fecharPorVenda(usuario, vendaId);
        }
    }

    public void setSincronizadorEstoque(SincronizadorEstoque sincronizadorEstoque) {
        this.sincronizadorEstoque = sincronizadorEstoque;
    }

    private void espelharNoLegado(EstoqueProduto estoque) {
        if (sincronizadorEstoque != null) {
            sincronizadorEstoque.espelharNoLegado(estoque);
        }
    }

    @Transactional
    public Venda finalizar(Usuario usuario,
                           long vendaId,
                           String idempotencyKey,
                           Integer numeroCaixaLegado) {
        return finalizar(usuario, vendaId, idempotencyKey, numeroCaixaLegado, null);
    }

    /**
     * Finaliza a venda com as formas de pagamento informadas pelo PDV. A soma
     * dos pagamentos precisa ser igual ao total; só o dinheiro entra na gaveta.
     * Sem pagamentos, a venda é tratada como dinheiro (compatibilidade).
     */
    @Transactional
    public Venda finalizar(Usuario usuario,
                           long vendaId,
                           String idempotencyKey,
                           Integer numeroCaixaLegado,
                           List<IntegracaoCaixaLegadoService.PagamentoInput> pagamentos) {
        validarPermissaoVenda(usuario);
        String chave = normalizarIdempotencyKey(idempotencyKey);
        // Bloqueia a venda durante a finalização para evitar processamento concorrente.
        Venda venda = vendaRepository.buscarPorIdComLock(vendaId)
                .orElseThrow(() -> new ErroNegocioException("VENDA_NAO_ENCONTRADA", "Venda nao encontrada."));
        List<VendaItem> itens = vendaItemRepository.listarAtivosPorVenda(venda.getId());
        String payloadLegado = criarPayloadFinalizacao(venda, itens, numeroCaixaLegado);
        String hashLegado = calcularPayloadHash(payloadLegado);
        String payloadHash = hashFinalizacaoComPagamentos(payloadLegado, pagamentos);

        LOGGER.info(
                "Iniciando finalizacao de venda. venda={} filial={} idempotencyKey={} itens={} caixaLegado={}",
                venda.getId(),
                venda.getFilialId(),
                chave,
                itens.size(),
                numeroCaixaLegado
        );

        // Reaproveita o resultado de uma requisição repetida em vez de baixar o estoque novamente.
        RegistroIdempotencia registroExistente = idempotenciaRepository
                .buscar(venda.getFilialId(), OPERACAO_FINALIZAR_VENDA, chave)
                .orElse(null);
        if (registroExistente != null) {
            Venda confirmada = resolverRegistroIdempotente(registroExistente, payloadHash, hashLegado, venda, pagamentos);
            // Também reconcilia uma comanda antiga, paga antes da mudança transacional.
            fecharComandaPaga(usuario, confirmada.getId());
            return confirmada;
        }
        RegistroIdempotencia registro = reservarIdempotencia(venda.getFilialId(), chave, payloadHash, venda.getId(), usuario.getRu());

        try {
            venda.exigirRascunho();
        } catch (IllegalStateException e) {
            throw new ErroNegocioException("VENDA_JA_FINALIZADA", "Venda nao pode ser finalizada novamente.");
        }

        if (itens.isEmpty()) {
            throw new ErroNegocioException("VENDA_SEM_ITENS", "Venda precisa de pelo menos um item ativo.");
        }

        // Monta a composição atual dos itens e reúne o consumo de cada produto.
        long inicioCalculo = System.nanoTime();
        List<MontagemComposicaoVendaService.ItemMontado> montados = itens.stream()
                .map(montagemService::montar)
                .toList();
        validarRascunhoContraEstadoAtual(montados);
        Map<Integer, BigDecimal> quantidadePorProduto = consolidarQuantidades(montados);
        long inicioLock = System.nanoTime();
        // Bloqueia os saldos da filial antes de validar e efetuar as baixas.
        Map<Integer, EstoqueProduto> estoques = bloquearEstoques(venda.getFilialId(), quantidadePorProduto);
        long fimLock = System.nanoTime();
        validarEstoques(quantidadePorProduto, estoques);
        LOGGER.info(
                "Composicao de venda calculada. venda={} filial={} produtosConsolidados={} tempoCalculoMs={} tempoLockMs={}",
                venda.getId(),
                venda.getFilialId(),
                quantidadePorProduto.size(),
                (inicioLock - inicioCalculo) / 1_000_000,
                (fimLock - inicioLock) / 1_000_000
        );

        // Registra o consumo e o custo de cada item para preservar o histórico da venda.
        List<VendaItemConsumo> consumos = new ArrayList<>();
        Map<Long, BigDecimal> custoTotalPorItem = new LinkedHashMap<>();
        Map<Long, Map<Long, BigDecimal>> custoTotalPorPartePorItem = new LinkedHashMap<>();
        Map<Long, MontagemComposicaoVendaService.ItemMontado> montadoPorItem = new LinkedHashMap<>();
        for (MontagemComposicaoVendaService.ItemMontado montado : montados) {
            BigDecimal custoItem = dinheiro(BigDecimal.ZERO);
            Map<Long, BigDecimal> custoPorParte = new LinkedHashMap<>();
            for (MontagemComposicaoVendaService.ConsumoPlanejado planejado : montado.consumos()) {
                EstoqueProduto estoque = estoques.get(planejado.produto().getId());
                VendaItemConsumo consumo = calculadoraCusto.criarConsumo(montado, planejado, estoque);
                consumos.add(consumo);
                custoItem = custoItem.add(consumo.getCustoTotalSnapshot()).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
                if (planejado.vendaItemParte() != null) {
                    custoPorParte.merge(
                            planejado.vendaItemParte().getId(),
                            consumo.getCustoTotalSnapshot(),
                            (a, b) -> a.add(b).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP)
                    );
                }
            }
            custoTotalPorItem.put(montado.item().getId(), custoItem);
            custoTotalPorPartePorItem.put(montado.item().getId(), custoPorParte);
            montadoPorItem.put(montado.item().getId(), montado);
        }

        // Efetua as saídas consolidadas por produto; os consumos serão vinculados a elas.
        Map<Integer, MovimentoEstoque> movimentosPorProduto = criarMovimentosSaida(
                venda,
                quantidadePorProduto,
                estoques,
                chave,
                usuario
        );

        // Soma preços, descontos, acréscimos, custos e margens dos itens da venda.
        BigDecimal subtotal = dinheiro(BigDecimal.ZERO);
BigDecimal descontoTotal = dinheiro(BigDecimal.ZERO);
BigDecimal acrescimoTotal = dinheiro(BigDecimal.ZERO);
BigDecimal custoTotalVenda = dinheiro(BigDecimal.ZERO);
BigDecimal margemTotalVenda = dinheiro(BigDecimal.ZERO);

for (VendaItem item : itens) {
    MontagemComposicaoVendaService.ItemMontado montado =
            Objects.requireNonNull(
                    montadoPorItem.get(item.getId()),
                    "Composicao nao encontrada para o item: " + item.getId()
            );

    BigDecimal custoItem = custoTotalPorItem.getOrDefault(
            item.getId(), dinheiro(BigDecimal.ZERO));

    BigDecimal acrescimoUnitarioOficial = montado.modificadores()
            .stream()
            .map(modificador -> modificador.getAcrescimoTotalSnapshot())
            .reduce(BigDecimal.ZERO, (total, acrescimo) -> total.add(acrescimo))
            .setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);

    item.aplicarSnapshotComercialComPrecoBase(
            item.getVariacaoItemCardapio(),
            montado.precoUnitarioBaseOficial(),
            item.getDescontoUnitario(),
            acrescimoUnitarioOficial
    );
            BigDecimal margemItem = calculadoraCusto.margemBruta(item.getSubtotal(), custoItem);
            item.aplicarCusto(
                    montado.fichaTecnica(),
                    montado.fichaTecnicaVersao(),
                    montado.numeroVersaoFicha(),
                    custoItem,
                    margemItem
            );
            vendaItemRepository.salvar(item);
            atualizarCustosDasPartes(montado, custoTotalPorPartePorItem.getOrDefault(item.getId(), Map.of()));
            BigDecimal subtotalBaseItem = item.getPrecoUnitarioBase()
                    .multiply(item.getQuantidade())
                    .setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
            subtotal = subtotal.add(subtotalBaseItem).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
            descontoTotal = descontoTotal.add(item.getDescontoUnitario().multiply(item.getQuantidade())).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
            acrescimoTotal = acrescimoTotal.add(item.getAcrescimoUnitario().multiply(item.getQuantidade())).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
            custoTotalVenda = custoTotalVenda.add(custoItem).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
            margemTotalVenda = margemTotalVenda.add(margemItem).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
        }

        // Vincula cada consumo ao movimento de saída para rastrear futuras devoluções.
        for (VendaItemConsumo consumo : consumos) {
            MovimentoEstoque movimento = movimentosPorProduto.get(consumo.getProduto().getId());
            consumo.vincularMovimento(movimento);
            consumoRepository.salvar(consumo);
        }
        registrarImpactosModificadores(montados, estoques);

        BigDecimal valorTotal = subtotal.subtract(descontoTotal).add(acrescimoTotal).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
        venda.finalizar(
                subtotal,
                descontoTotal,
                acrescimoTotal,
                valorTotal,
                custoTotalVenda,
                margemTotalVenda,
                chave,
                numeroCaixaLegado,
                usuario == null ? null : usuario.getRu()
        );
        venda = vendaRepository.salvar(venda);
        // Registra a venda e seus pagamentos no fluxo de caixa existente.
        integracaoCaixaLegadoService.registrarPagamentosEVenda(usuario, venda, valorTotal, numeroCaixaLegado, pagamentos);
        // O cartão só fica livre se a mesma transação confirmar venda, caixa e estoque.
        fecharComandaPaga(usuario, venda.getId());
        registro.concluir(venda.getId());
        idempotenciaRepository.salvar(registro);
        auditar(usuario, "VENDA_FINALIZADA", "Venda " + venda.getId() + " finalizada com baixa decimal.");
        LOGGER.info(
                "Venda finalizada com sucesso. venda={} filial={} idempotencyKey={} valorTotal={} custoTotal={}",
                venda.getId(),
                venda.getFilialId(),
                chave,
                valorTotal,
                custoTotalVenda
        );
        return buscarFinalizada(venda.getId());
    }

    private void atualizarCustosDasPartes(MontagemComposicaoVendaService.ItemMontado montado,
                                          Map<Long, BigDecimal> custoPorParte) {
        if (!montado.composicaoMultipla()) {
            return;
        }
        for (VendaItemParte parte : montado.partes()) {
            parte.atualizarCustoReferencia(custoPorParte.getOrDefault(parte.getId(), dinheiro(BigDecimal.ZERO)));
            vendaItemParteRepository.salvar(parte);
        }
    }

    private void registrarImpactosModificadores(List<MontagemComposicaoVendaService.ItemMontado> montados,
                                                Map<Integer, EstoqueProduto> estoques) {
        for (MontagemComposicaoVendaService.ItemMontado montado : montados) {
            Map<Long, VendaItemModificador> modificadorPorOpcao = montado.modificadores().stream()
                    .collect(java.util.stream.Collectors.toMap(
                            modificador -> modificador.getOpcaoModificador().getId(),
                            java.util.function.Function.identity(),
                            (a, b) -> a,
                            LinkedHashMap::new
                    ));
            for (MontagemConfiguracaoItemService.ImpactoPlanejado impacto : montado.impactos()) {
                VendaItemModificador modificador = modificadorPorOpcao.get(impacto.selecao().opcao().getId());
                if (modificador == null) {
                    continue;
                }
                EstoqueProduto estoque = estoques.get(impacto.produto().getId());
                BigDecimal custoUnitario = estoque == null || estoque.getCustoMedio() == null
                        ? BigDecimal.ZERO
                        : estoque.getCustoMedio().setScale(8, RoundingMode.HALF_UP);
                BigDecimal quantidadeTotal = impacto.quantidadeDeltaBase()
                        .multiply(montado.item().getQuantidade())
                        .setScale(6, RoundingMode.HALF_UP);
                BigDecimal valorImpacto = quantidadeTotal
                        .multiply(custoUnitario)
                        .setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
                modificadorImpactoRepository.salvar(new VendaItemModificadorImpacto(
                        0,
                        modificador,
                        null,
                        impacto.produto(),
                        impacto.tipoEfeito(),
                        quantidadeTotal,
                        custoUnitario,
                        valorImpacto
                ));
            }
        }
    }

    private Map<Integer, BigDecimal> consolidarQuantidades(List<MontagemComposicaoVendaService.ItemMontado> montados) {
        Map<Integer, BigDecimal> quantidadePorProduto = new TreeMap<>();
        for (MontagemComposicaoVendaService.ItemMontado montado : montados) {
            for (MontagemComposicaoVendaService.ConsumoPlanejado consumo : montado.consumos()) {
                quantidadePorProduto.merge(
                        consumo.produto().getId(),
                        consumo.quantidadeBaseTotal(),
                        (a, b) -> a.add(b).setScale(6, RoundingMode.HALF_UP)
                );
            }
        }
        return quantidadePorProduto;
    }

    private void validarRascunhoContraEstadoAtual(List<MontagemComposicaoVendaService.ItemMontado> montados) {
        for (MontagemComposicaoVendaService.ItemMontado montado : montados) {
            VendaItem item = montado.item();
            BigDecimal precoRascunho = dinheiro(item.getPrecoUnitarioBase());
            BigDecimal precoAtual = dinheiro(montado.precoUnitarioBaseOficial());
            if (precoRascunho.compareTo(precoAtual) != 0) {
                throw new ErroNegocioException(
                        item.isComposicaoMultipla() ? "CONFIGURACAO_MULTISSABOR_ALTERADA" : "PRECO_VARIACAO_ALTERADO",
                        item.isComposicaoMultipla()
                                ? "Preco oficial da composicao multissabor foi alterado desde a inclusao no rascunho."
                                : "Preco da variacao foi alterado desde a inclusao no rascunho.",
                        Map.of(
                                "variacaoId", item.getVariacaoItemCardapio().getId(),
                                "precoAnterior", precoRascunho,
                                "precoAtual", precoAtual
                        )
                );
            }

            if (montado.fichaTecnicaVersao() == null || item.getFichaTecnicaVersaoObservada() == null) {
                continue;
            }
            long versaoObservada = item.getFichaTecnicaVersaoObservada().getId();
            long versaoAtual = montado.fichaTecnicaVersao().getId();
            if (versaoObservada != versaoAtual) {
                throw new ErroNegocioException(
                        "FICHA_PUBLICADA_ALTERADA",
                        "Versao publicada da ficha tecnica foi alterada desde a inclusao no rascunho.",
                        Map.of(
                                "variacaoId", item.getVariacaoItemCardapio().getId(),
                                "fichaTecnicaId", montado.fichaTecnica().getId(),
                                "versaoObservadaId", versaoObservada,
                                "numeroVersaoObservada", item.getNumeroVersaoFichaObservada(),
                                "versaoAtualId", versaoAtual,
                                "numeroVersaoAtual", montado.numeroVersaoFicha()
                        )
                );
            }
        }
    }

    private Map<Integer, EstoqueProduto> bloquearEstoques(Long filialId, Map<Integer, BigDecimal> quantidadePorProduto) {
        Map<Integer, EstoqueProduto> estoques = new LinkedHashMap<>();
        quantidadePorProduto.keySet().stream().sorted().forEach(produtoId -> {
            EstoqueProduto estoque = estoqueProdutoRepository.buscarPorFilialEProdutoComLock(filialId, produtoId)
                    .orElseThrow(() -> new ErroNegocioException(
                            "ESTOQUE_PRODUTO_NAO_CONFIGURADO",
                            "Produto sem estoque decimal configurado para a filial.",
                            Map.of("produtoId", produtoId, "filialId", filialId)
                    ));
            estoques.put(produtoId, estoque);
        });
        return estoques;
    }

    private void validarEstoques(Map<Integer, BigDecimal> quantidadePorProduto,
                                 Map<Integer, EstoqueProduto> estoques) {
        for (Map.Entry<Integer, BigDecimal> entry : quantidadePorProduto.entrySet()) {
            EstoqueProduto estoque = estoques.get(entry.getKey());
            Produto produto = estoque.getProduto();
            BigDecimal necessaria = entry.getValue();
            if (estoque.getCustoMedio() == null || estoque.getCustoMedio().compareTo(BigDecimal.ZERO) <= 0) {
                throw new ErroNegocioException(
                        "CUSTO_MEDIO_INDISPONIVEL",
                        "Produto sem custo medio valido para venda.",
                        Map.of("produtoId", produto.getId(), "produto", produto.getNome())
                );
            }
            BigDecimal disponivel = estoque.quantidadeDisponivel();
            if (disponivel.compareTo(necessaria) < 0) {
                Map<String, Object> detalhes = new LinkedHashMap<>();
                detalhes.put("produtoId", produto.getId());
                detalhes.put("produto", produto.getNome());
                detalhes.put("quantidadeNecessaria", necessaria);
                detalhes.put("quantidadeDisponivel", disponivel);
                detalhes.put("unidade", produto.getUnidadeBase() == null ? null : produto.getUnidadeBase().getCodigo());
                LOGGER.warn(
                        "Estoque insuficiente na finalizacao. produto={} necessario={} disponivel={}",
                        produto.getId(),
                        necessaria,
                        disponivel
                );
                throw new ErroNegocioException(
                        "ESTOQUE_INSUFICIENTE",
                        "Estoque insuficiente para finalizar a venda.",
                        detalhes
                );
            }
        }
    }

    private Map<Integer, MovimentoEstoque> criarMovimentosSaida(Venda venda,
                                                                Map<Integer, BigDecimal> quantidadePorProduto,
                                                                Map<Integer, EstoqueProduto> estoques,
                                                                String chave,
                                                                Usuario usuario) {
        Map<Integer, MovimentoEstoque> movimentos = new LinkedHashMap<>();
        for (Integer produtoId : quantidadePorProduto.keySet().stream().sorted().toList()) {
            BigDecimal quantidade = quantidadePorProduto.get(produtoId);
            EstoqueProduto estoque = estoques.get(produtoId);
            BigDecimal saldoAnterior = estoque.getQuantidadeAtual();
            BigDecimal custoMedioAnterior = estoque.getCustoMedio();
            BigDecimal valorAnterior = estoque.valorEstoque();
            BigDecimal custoTotal = quantidade.multiply(custoMedioAnterior).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
            estoque.aplicarSaida(quantidade, custoMedioAnterior, true);
            BigDecimal saldoPosterior = estoque.getQuantidadeAtual();
            BigDecimal custoMedioPosterior = estoque.getCustoMedio();
            BigDecimal valorPosterior = estoque.valorEstoque();
            estoqueProdutoRepository.salvar(estoque);
            espelharNoLegado(estoque);
            MovimentoEstoque movimento = movimentoRepository.salvar(new MovimentoEstoque(
                    0,
                    venda.getFilialId(),
                    estoque.getProduto(),
                    TipoMovimentoEstoque.SAIDA_VENDA,
                    quantidade,
                    saldoAnterior,
                    saldoPosterior,
                    custoMedioAnterior,
                    custoTotal,
                    custoMedioAnterior,
                    custoMedioPosterior,
                    valorAnterior,
                    valorPosterior,
                    "VENDA",
                    venda.getId(),
                    usuario == null ? null : usuario.getRu(),
                    "Saida por venda #" + venda.getId(),
                    null,
                    chave,
                    null
            ));
            movimentos.put(produtoId, movimento);
        }
        return movimentos;
    }

    private Venda resolverRegistroIdempotente(
            RegistroIdempotencia registro, String payloadHash, String hashLegado, Venda venda,
            List<IntegracaoCaixaLegadoService.PagamentoInput> pagamentos) {
        if (!Objects.equals(registro.getRecursoId(), venda.getId())) {
            throw new ConflitoIdempotenciaException("Mesma chave de idempotencia pertence a outra venda.");
        }
        if (!registro.mesmoPayload(payloadHash)) {
            // Registros anteriores à inclusão dos pagamentos no hash continuam válidos
            // somente quando os pagamentos persistidos comprovam a equivalência.
            if (!registro.mesmoPayload(hashLegado)) {
                throw new ConflitoIdempotenciaException("Mesma chave de idempotencia foi reutilizada com payload diferente.");
            }
            if (registro.estaConcluida() && !integracaoCaixaLegadoService.pagamentosCorrespondemAoRegistrado(venda, pagamentos)) {
                throw new ConflitoIdempotenciaException("Nao foi possivel comprovar que os pagamentos correspondem a tentativa original. Confira a venda registrada.");
            }
        }
        if (registro.estaProcessando()) {
            throw new ErroNegocioException(
                    "VENDA_EM_PROCESSAMENTO",
                    "Operacao idempotente ainda esta em processamento. Reenvie a mesma requisicao em instantes."
            );
        }
        return vendaRepository.buscarPorId(registro.getRecursoId())
                .orElseThrow(() -> new IllegalStateException("Venda idempotente nao encontrada."));
    }

    private RegistroIdempotencia reservarIdempotencia(Long filialId, String chave, String payloadHash, long vendaId, long operadorRu) {
        try {
            RegistroIdempotencia registro = RegistroIdempotencia.iniciar(
                    filialId, OPERACAO_FINALIZAR_VENDA, chave, payloadHash, vendaId);
            if (operadorRu > 0) registro.identificarOperador(operadorRu);
            return idempotenciaRepository.salvarEFlush(registro);
        } catch (DataIntegrityViolationException e) {
            throw new ErroNegocioException(
                    "VENDA_EM_PROCESSAMENTO",
                    "A chave de idempotencia foi registrada por outra transacao concorrente. Reenvie a mesma requisicao."
            );
        }
    }

    public record RecuperacaoPagamento(boolean executada, boolean cancelada) {}

    /**
     * Confirma somente o registro financeiro interno. Nao realiza nem estorna
     * cobrancas externas. O lock da venda serializa a recuperacao com a finalizacao.
     */
    @Transactional
    public RecuperacaoPagamento recuperarPagamento(Usuario usuario, long vendaId, String chaveBruta) {
        validarPermissaoVenda(usuario);
        String chave = normalizarIdempotencyKey(chaveBruta);
        Venda venda = vendaRepository.buscarPorIdComLock(vendaId)
                .orElseThrow(() -> new ErroNegocioException("VENDA_NAO_ENCONTRADA", "Venda nao encontrada."));
        var existente = idempotenciaRepository.buscar(venda.getFilialId(), OPERACAO_FINALIZAR_VENDA, chave);
        if (existente.isPresent()) {
            RegistroIdempotencia registro = existente.get();
            if (!Objects.equals(registro.getRecursoId(), vendaId)
                    || !Objects.equals(registro.getOperadorRu(), usuario.getRu())) {
                throw new SecurityException("A tentativa nao pertence a este operador e venda.");
            }
            if (!registro.estaConcluida()) {
                throw new ConflitoIdempotenciaException("Resultado ainda nao confirmado.");
            }
            if (registro.mesmoPayload(RECUPERACAO_CANCELADA)) {
                return new RecuperacaoPagamento(false, true);
            }
            if (venda.getStatus() == model.StatusVenda.RASCUNHO) {
                throw new ConflitoIdempotenciaException("Registro financeiro inconsistente. Confira a venda.");
            }
            return new RecuperacaoPagamento(true, false);
        }
        // Ausencia de recibo so prova que esta tentativa nao registrou pagamento.
        // Bloqueia qualquer chegada tardia da mesma chave, mesmo se a venda mudar.
        RegistroIdempotencia marcador = RegistroIdempotencia.iniciar(venda.getFilialId(),
                OPERACAO_FINALIZAR_VENDA, chave, RECUPERACAO_CANCELADA, vendaId);
        marcador.identificarOperador(usuario.getRu());
        marcador.concluir(vendaId);
        try {
            idempotenciaRepository.salvarEFlush(marcador);
        } catch (DataIntegrityViolationException e) {
            throw new ConflitoIdempotenciaException("Outra tentativa registrou a chave. Consulte novamente.");
        }
        return new RecuperacaoPagamento(false, true);
    }

    private Venda buscarFinalizada(long vendaId) {
        return vendaRepository.buscarPorId(vendaId)
                .orElseThrow(() -> new IllegalStateException("Venda finalizada nao encontrada."));
    }

    private void validarPermissaoVenda(Usuario usuario) {
        if (usuario == null
                || usuario.getClasse() == null
                || !usuario.getClasse().possuiPermissao(Permissao.VER_VENDAS)) {
            throw new SecurityException("Voce nao tem permissao para finalizar venda.");
        }
    }

    private static String normalizarIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key e obrigatoria para finalizar venda.");
        }
        String chave = idempotencyKey.trim();
        if (chave.length() > 120) throw new IllegalArgumentException("Idempotency-Key invalida.");
        return chave;
    }

    private static String criarPayloadFinalizacao(
        Venda venda,
        List<VendaItem> itens,
        Integer numeroCaixaLegado) {

    StringBuilder payload = new StringBuilder()
            .append("operacao=").append(OPERACAO_FINALIZAR_VENDA)
            .append("|venda=").append(venda.getId())
            .append("|filial=").append(venda.getFilialId())
            .append("|caixa=").append(
                    numeroCaixaLegado == null ? "" : numeroCaixaLegado);

    itens.stream()
            .sorted(Comparator.comparingLong(
                    (VendaItem item) -> item.getId()))
            .forEach(item -> {
                var fichaObservada = item.getFichaTecnicaVersaoObservada();
                String modHash = item.getConfiguracaoModificadoresHashObservada();
                String multiHash = item.getConfiguracaoMultissaborHashObservada();
                String resumoPartes = item.getResumoPartesSnapshot();

                payload.append("|item=").append(item.getId())
                        .append(",variacao=").append(item.getVariacaoItemCardapio().getId())
                        .append(",qtd=").append(item.getQuantidade())
                        .append(",preco=").append(item.getPrecoUnitarioBase())
                        .append(",fichaObs=").append(
                                fichaObservada == null ? "" : fichaObservada.getId())
                        .append(",modHash=").append(
                                modHash == null ? "" : modHash)
                        .append(",multi=").append(item.isComposicaoMultipla())
                        .append(",multiHash=").append(
                                multiHash == null ? "" : multiHash)
                        .append(",partes=").append(
                                resumoPartes == null ? "" : resumoPartes);
            });

    return payload.toString();
}

    /**
     * Assinatura v2: inclui todos os dados financeiros enviados, além do contexto
     * original. Comprimentos explícitos evitam ambiguidade de separadores no NSU.
     */
    static String hashFinalizacaoComPagamentos(String payloadLegado,
            List<IntegracaoCaixaLegadoService.PagamentoInput> pagamentos) {
        StringBuilder payload = new StringBuilder("FINALIZACAO_V2|");
        anexarCampo(payload, payloadLegado);
        if (pagamentos == null || pagamentos.isEmpty()) {
            anexarCampo(payload, "IMPLICITO");
        } else {
            anexarCampo(payload, Integer.toString(pagamentos.size()));
            for (var pagamento : pagamentos) {
                if (pagamento == null) {
                    anexarCampo(payload, null);
                    continue;
                }
                anexarCampo(payload, pagamento.forma() == null ? null : pagamento.forma().name());
                anexarCampo(payload, decimalCanonico(pagamento.valor()));
                anexarCampo(payload, decimalCanonico(pagamento.valorRecebido()));
                anexarCampo(payload, pagamento.nsu() == null || pagamento.nsu().isBlank() ? null : pagamento.nsu().trim());
            }
        }
        return calcularPayloadHash(payload.toString());
    }

    private static String decimalCanonico(BigDecimal valor) {
        return valor == null ? null : valor.stripTrailingZeros().toString();
    }

    private static void anexarCampo(StringBuilder payload, String valor) {
        if (valor == null) payload.append("-1:");
        else payload.append(valor.length()).append(':').append(valor);
    }

    private static String calcularPayloadHash(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponivel para idempotencia.", e);
        }
    }

    private static BigDecimal dinheiro(BigDecimal valor) {
        return (valor == null ? BigDecimal.ZERO : valor).setScale(ESCALA_DINHEIRO, RoundingMode.HALF_UP);
    }

    private void auditar(Usuario usuario, String acao, String descricao) {
        logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), acao, descricao));
    }
}
