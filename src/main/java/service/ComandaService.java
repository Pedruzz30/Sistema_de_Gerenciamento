package service;

import model.CanalVenda;
import model.Comanda;
import model.LogAcao;
import model.Permissao;
import model.Usuario;
import model.Venda;
import model.VendaItem;
import model.VariacaoItemCardapio;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import repository.ComandaRepository;
import repository.LogRepository;
import repository.VendaItemModificadorRepository;
import repository.VendaItemRepository;
import repository.VendaRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Comandas de quem consome na loja. Abrir cria a venda em rascunho; os itens entram pelas
 * rotas de sempre da venda; pagar no caixa finaliza a venda e fecha a comanda.
 */
public class ComandaService {

    public record Resumo(int numero, long vendaId, LocalDateTime abertaEm, BigDecimal itens, BigDecimal total, String cliente) {
        public Resumo(int numero, long vendaId, LocalDateTime abertaEm, BigDecimal itens, BigDecimal total) {
            this(numero, vendaId, abertaEm, itens, total, null);
        }
    }

    private final ComandaRepository comandaRepository;
    private final VendaService vendaService;
    private final VendaRepository vendaRepository;
    private final VendaItemRepository itemRepository;
    private final LogRepository logRepository;
    private final Clock clock;
    private VendaItemService vendaItemService;
    private VendaItemModificadorRepository modificadorRepository;

    private CozinhaService cozinha;

    /** Pedido impresso para a cozinha: lançar, tirar e transferir avisam a cozinha. */
    public void setCozinha(CozinhaService cozinha) {
        this.cozinha = cozinha;
    }

    /** Manda para a cozinha o que é dela e ainda não foi (o caixa chama ao guardar a comanda). */
    @Transactional
    public boolean enviarCozinha(Usuario usuario, int numero) {
        return enviarCozinha(usuario, numero, null);
    }

    @Transactional
    public boolean enviarCozinha(Usuario usuario, int numero, Long vendaEsperada) {
        Comanda comanda = comandaObservada(numero, vendaEsperada);
        travarRascunho(comanda.getVendaId());
        return cozinha != null && cozinha.enviar(usuario, comanda.getVendaId()).isPresent();
    }

    /** Para transferir parte de um item: reduz a linha de origem e cria outra no destino. */
    public void setTransferencia(VendaItemService vendaItemService, VendaItemModificadorRepository modificadorRepository) {
        this.vendaItemService = vendaItemService;
        this.modificadorRepository = modificadorRepository;
    }

    public ComandaService(ComandaRepository comandaRepository,
                          VendaService vendaService,
                          VendaRepository vendaRepository,
                          VendaItemRepository itemRepository,
                          LogRepository logRepository,
                          Clock clock) {
        this.comandaRepository = comandaRepository;
        this.vendaService = vendaService;
        this.vendaRepository = vendaRepository;
        this.itemRepository = itemRepository;
        this.logRepository = logRepository;
        this.clock = clock;
    }

    /** Bipar o cartão: devolve a comanda aberta com esse número, ou abre uma nova. */
    @Transactional
    public Comanda abrirOuRetomar(Usuario usuario, int numero) {
        return abrirOuRetomar(usuario, numero, null);
    }

    /**
     * Igual, anotando o nome do cliente. Nome em branco não mexe no que já está anotado; um nome
     * diferente troca (quem digitou está vendo a comanda), e a troca fica no log.
     */
    @Transactional
    public Comanda abrirOuRetomar(Usuario usuario, int numero, String cliente) {
        return abrirOuRetomar(usuario, numero, cliente, null);
    }

    /** null: leitura deliberada do cartão; 0: criar somente se livre; positivo: retomar a venda observada. */
    @Transactional
    public Comanda abrirOuRetomar(Usuario usuario, int numero, String cliente, Long vendaEsperada) {
        Comanda.validarNumero(numero);
        String nome = Comanda.normalizarCliente(cliente);
        if (vendaEsperada != null && vendaEsperada < 0) {
            throw new IllegalArgumentException("Identidade da venda invalida.");
        }
        if (vendaEsperada != null && vendaEsperada > 0) {
            Comanda comanda = comandaObservada(numero, vendaEsperada);
            travarRascunho(comanda.getVendaId());
            if (nome != null && !nome.equals(comanda.getCliente())) return trocarCliente(usuario, comanda, nome);
            return comanda;
        }
        Optional<Comanda> aberta = comandaRepository.buscarAbertaPorNumero(numero);
        if (vendaEsperada != null && aberta.isPresent()) {
            throw new ErroNegocioException("COMANDA_JA_ABERTA", "Este cartão já está ocupado. Escolha outro número.");
        }
        if (aberta.isPresent()) {
            Comanda comanda = aberta.get();
            if (nome != null && !nome.equals(comanda.getCliente())) {
                return trocarCliente(usuario, comanda, nome);
            }
            return comanda;
        }
        return criarComanda(usuario, numero, nome);
    }

    private Comanda criarComanda(Usuario usuario, int numero, String nome) {
        Venda venda = vendaService.criarVenda(usuario, null, CanalVenda.SALAO, List.of());
        try {
            Comanda nova = new Comanda(numero, venda.getId(), usuario == null ? null : usuario.getRu(), LocalDateTime.now(clock));
            nova.definirCliente(nome);
            Comanda comanda = comandaRepository.salvar(nova);
            logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "COMANDA_ABERTA",
                    "Comanda " + numero + (nome == null ? "" : " (" + nome + ")") + " aberta (venda " + venda.getId() + ")."));
            return comanda;
        } catch (DataIntegrityViolationException e) {
            // Outro caixa abriu o mesmo número no mesmo instante.
            throw new ErroNegocioException("COMANDA_JA_ABERTA", "A comanda " + numero + " acabou de ser aberta em outro caixa. Bipe de novo.");
        }
    }

    /** Anota, corrige ou apaga (em branco) o nome do cliente de uma comanda aberta. */
    @Transactional
    public Comanda definirCliente(Usuario usuario, int numero, String cliente) {
        return definirCliente(usuario, numero, cliente, null);
    }

    @Transactional
    public Comanda definirCliente(Usuario usuario, int numero, String cliente, Long vendaEsperada) {
        Comanda comanda = comandaObservada(numero, vendaEsperada);
        String nome = Comanda.normalizarCliente(cliente);
        if (Objects.equals(nome, comanda.getCliente())) {
            return comanda;
        }
        return trocarCliente(usuario, comanda, nome);
    }

    private Comanda trocarCliente(Usuario usuario, Comanda comanda, String nome) {
        // O nome não pode ser gravado sobre uma comanda que acabou de ser paga/cancelada.
        travarRascunho(comanda.getVendaId());
        String antes = comanda.getCliente();
        comanda.definirCliente(nome);
        Comanda salva = comandaRepository.salvar(comanda);
        logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "COMANDA_CLIENTE",
                "Comanda " + comanda.getNumero() + ": cliente " + (antes == null ? "sem nome" : "\"" + antes + "\"")
                        + " -> " + (nome == null ? "sem nome" : "\"" + nome + "\"") + "."));
        return salva;
    }

    public record Identidade(int numero, long vendaId, String cliente) {}

    /** Consulta leve, sem carregar itens ou calcular o total de todas as comandas. */
    @Transactional(readOnly = true)
    public Identidade identidade(int numero) {
        Comanda.validarNumero(numero);
        return comandaRepository.buscarAbertaPorNumero(numero)
                .map(c -> new Identidade(numero, c.getVendaId(), c.getCliente()))
                .orElseGet(() -> new Identidade(numero, 0L, null));
    }

    @Transactional(readOnly = true)
    public List<Resumo> listarAbertas() {
        List<Comanda> abertas = comandaRepository.listarAbertas();
        var totais = itemRepository.totaisAtivosPorVendas(abertas.stream().map(Comanda::getVendaId).toList());
        return abertas.stream().map(c -> {
            var valores = totais.getOrDefault(c.getVendaId(), VendaItemRepository.Totais.ZERO);
            return new Resumo(c.getNumero(), c.getVendaId(), c.getAbertaEm(),
                    valores.quantidade().stripTrailingZeros(), valores.total().setScale(2, RoundingMode.HALF_UP), c.getCliente());
        }).toList();
    }

    public record PaginaHistorico(java.time.LocalDate inicio, java.time.LocalDate fim, int pagina,
                                   boolean temProxima, List<ComandaRepository.Historico> registros) {}

    /** Histórico local da loja. Não confundir valor registrado da venda com faturamento líquido. */
    @Transactional(readOnly = true)
    public PaginaHistorico historico(java.time.LocalDate inicio, java.time.LocalDate fim,
                                     Integer numero, Comanda.Status status, int pagina) {
        java.time.LocalDate hoje = java.time.LocalDate.now(clock);
        java.time.LocalDate ate = fim == null ? hoje : fim;
        java.time.LocalDate de = inicio == null ? ate.minusDays(6) : inicio;
        if (de.isAfter(ate) || java.time.temporal.ChronoUnit.DAYS.between(de, ate) > 30
                || ate.isAfter(hoje) || pagina < 0 || pagina > 399 || status == Comanda.Status.ABERTA) {
            throw new IllegalArgumentException("Informe um periodo de ate 31 dias, sem datas futuras, e pagina valida.");
        }
        if (numero != null) Comanda.validarNumero(numero);
        int tamanho = 25;
        // Slice consulta uma linha extra, sem COUNT e sem próxima página vazia.
        var registros = comandaRepository.listarHistorico(ProdutoEstoqueService.FILIAL_PADRAO_ID,
                de.atStartOfDay(), ate.plusDays(1).atStartOfDay(), numero, status, pagina, tamanho);
        return new PaginaHistorico(de, ate, pagina, registros.temProxima() && pagina < 399, registros.registros());
    }

    private Resumo resumir(Comanda comanda) {
        List<VendaItem> itens = itemRepository.listarAtivosPorVenda(comanda.getVendaId());
        BigDecimal quantidade = itens.stream()
                .map(item -> item.getQuantidade())
                .reduce(BigDecimal.ZERO, (acumulado, valor) -> acumulado.add(valor));
        BigDecimal total = itens.stream()
                .map(item -> item.getSubtotal())
                .reduce(BigDecimal.ZERO, (acumulado, valor) -> acumulado.add(valor));
        return new Resumo(comanda.getNumero(), comanda.getVendaId(), comanda.getAbertaEm(),
                quantidade.stripTrailingZeros(), total.setScale(2, RoundingMode.HALF_UP), comanda.getCliente());
    }

    /** Chamado depois que a venda é paga no caixa. Venda sem comanda não muda nada. */
    @Transactional
    public void fecharPorVenda(Usuario usuario, long vendaId) {
        comandaRepository.buscarPorVendaId(vendaId).filter(comanda -> comanda.isAberta()).ifPresent(comanda -> {
            comanda.fechar(LocalDateTime.now(clock));
            comandaRepository.salvar(comanda);
            logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "COMANDA_FECHADA",
                    "Comanda " + comanda.getNumero() + " paga (venda " + vendaId + ")."));
        });
    }

    /** Comanda aberta por engano. Com itens, é preciso tirar os itens antes. */
    @Transactional
    public void cancelarVazia(Usuario usuario, int numero) {
        cancelarVazia(usuario, numero, null);
    }

    @Transactional
    public void cancelarVazia(Usuario usuario, int numero, Long vendaEsperada) {
        Comanda comanda = comandaObservada(numero, vendaEsperada);
        // Mesmo lock usado por lançamento/finalização: uma conta vazia não pode
        // desaparecer enquanto outro terminal adiciona itens.
        Venda venda = travarRascunho(comanda.getVendaId());
        cancelarComandaEVendaVazias(usuario, comanda, venda, "Comanda excluida vazia.");
        logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "COMANDA_CANCELADA",
                "Comanda " + numero + " excluida vazia."));
    }

    public record ItemTransferido(long itemId, BigDecimal quantidade,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            BigDecimal quantidadeEsperada) {
        public ItemTransferido(long itemId, BigDecimal quantidade) {
            this(itemId, quantidade, null);
        }
    }

    public record Transferencia(int destino, long vendaDestinoId, int itensMovidos, boolean origemVazia,
                                Integer comandaOrigemFechada) {}

    /**
     * Passa itens de uma venda em rascunho (outra comanda ou o balcão) para a comanda de destino,
     * abrindo-a se preciso. Tudo ou nada. Se a comanda de origem ficar vazia, ela fecha: é o
     * "juntar comandas".
     */
    @Transactional
    public Transferencia transferir(Usuario usuario, int numeroDestino, long vendaOrigemId, List<ItemTransferido> itens) {
        return transferir(usuario, numeroDestino, vendaOrigemId, itens, null);
    }

    @Transactional
    public Transferencia transferir(Usuario usuario, int numeroDestino, long vendaOrigemId,
                                    List<ItemTransferido> itens, Long vendaDestinoEsperada) {
        validarItensOperacao(itens, ItemTransferido::itemId, ItemTransferido::quantidade,
                "TRANSFERENCIA", "Escolha o que transferir.");
        Comanda destino;
        if (vendaDestinoEsperada == null) {
            destino = abrirOuRetomar(usuario, numeroDestino);
        } else {
            var aberta = comandaRepository.buscarAbertaPorNumero(numeroDestino);
            if (vendaDestinoEsperada == 0 && aberta.isEmpty()) {
                Comanda.validarNumero(numeroDestino);
                destino = criarComanda(usuario, numeroDestino, null);
            } else if (aberta.isPresent() && aberta.get().getVendaId() == vendaDestinoEsperada) {
                destino = aberta.get();
            } else {
                throw new ErroNegocioException("COMANDA_DESTINO_ALTERADA", "A comanda de destino mudou. Confira o cliente antes de transferir.");
            }
        }
        if (destino.getVendaId() == vendaOrigemId) {
            throw new ErroNegocioException("TRANSFERENCIA_MESMA_COMANDA", "Os itens já estão na comanda " + numeroDestino + ".");
        }
        // Trava as duas vendas sempre na mesma ordem, para dois caixas não se travarem.
        long primeira = Math.min(vendaOrigemId, destino.getVendaId());
        long segunda = Math.max(vendaOrigemId, destino.getVendaId());
        Venda a = travarRascunho(primeira);
        Venda b = travarRascunho(segunda);
        Venda vendaDestino = a.getId() == destino.getVendaId() ? a : b;
        Venda vendaOrigem = a.getId() == vendaOrigemId ? a : b;

        int movidos = 0;
        for (ItemTransferido pedido : itens) {
            BigDecimal quantidade = pedido.quantidade();
            VendaItem item = itemRepository.buscarPorId(pedido.itemId())
                    .filter(i -> i.getVenda().getId() == vendaOrigemId && i.getStatus() == model.StatusVendaItem.ATIVO)
                    .orElseThrow(() -> new ErroNegocioException("ITEM_VENDA_NAO_ENCONTRADO", "Item não encontrado nesta conta."));
            conferirQuantidadeObservada(pedido.quantidadeEsperada(), item);
            int comparacao = quantidade.compareTo(item.getQuantidade());
            if (comparacao > 0) {
                throw new ErroNegocioException("TRANSFERENCIA_QUANTIDADE", "Só há " + item.getQuantidade().stripTrailingZeros().toPlainString()
                        + " de " + item.getNomeItemSnapshot() + " para transferir.");
            }
            if (comparacao == 0) {
                item.transferirPara(vendaDestino);
                itemRepository.salvar(item);
            } else {
                boolean temAdicionais = item.isComposicaoMultipla()
                        || (modificadorRepository != null && !modificadorRepository.listarPorItem(item.getId()).isEmpty());
                if (temAdicionais || vendaItemService == null) {
                    throw new ErroNegocioException("TRANSFERENCIA_ITEM_INTEIRO",
                            item.getNomeItemSnapshot() + " tem adicionais: transfira o item inteiro.");
                }
                VendaItem novo = item.separarPara(vendaDestino, quantidade);
                itemRepository.salvar(item);
                novo = itemRepository.salvar(novo);
                if (cozinha != null) cozinha.moverEnviado(item.getId(), novo.getId(), quantidade);
            }
            movidos++;
        }

        boolean origemVazia = itemRepository.listarAtivosPorVenda(vendaOrigemId).isEmpty();
        Integer fechada = null;
        if (origemVazia) {
            Optional<Comanda> origem = comandaRepository.buscarPorVendaId(vendaOrigemId).filter(comanda -> comanda.isAberta());
            if (origem.isPresent()) {
                cancelarComandaEVendaVazias(usuario, origem.get(), vendaOrigem, "Comanda juntada por transferencia.");
                fechada = origem.get().getNumero();
            }
        }
        logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "COMANDA_TRANSFERENCIA",
                movidos + " item(ns) da venda " + vendaOrigemId + " para a comanda " + numeroDestino
                        + (fechada != null ? "; comanda " + fechada + " juntada e fechada." : ".")));
        return new Transferencia(numeroDestino, vendaDestino.getId(), movidos, origemVazia, fechada);
    }

    public record ItemLancado(long variacaoId, BigDecimal quantidade) {}

    public record LinhaDetalhe(String nome, String variacao, BigDecimal quantidade, BigDecimal subtotal) {}

    public record Detalhe(int numero, long vendaId, LocalDateTime abertaEm, BigDecimal itens, BigDecimal total,
                          List<LinhaDetalhe> linhas, String cliente) {}

    /** O que já está na comanda aberta, para o celular mostrar. */
    @Transactional(readOnly = true)
    public Detalhe detalhar(int numero) {
        Comanda comanda = comandaRepository.buscarAbertaPorNumero(numero)
                .orElseThrow(() -> new ErroNegocioException("COMANDA_NAO_ENCONTRADA", "Nao ha comanda aberta com o numero " + numero + "."));
        return detalhar(comanda);
    }

    private Detalhe detalhar(Comanda comanda) {
        List<VendaItem> itens = itemRepository.listarAtivosPorVenda(comanda.getVendaId());
        List<LinhaDetalhe> linhas = itens.stream()
                .map(i -> {
                    VariacaoItemCardapio variacao = i.getVariacaoItemCardapio();
                    return new LinhaDetalhe(i.getNomeItemSnapshot(),
                            variacao == null ? "" : variacao.getNome(),
                            i.getQuantidade().stripTrailingZeros(),
                            i.getSubtotal().setScale(2, RoundingMode.HALF_UP));
                })
                .toList();
        BigDecimal quantidade = itens.stream().map(VendaItem::getQuantidade)
                .reduce(BigDecimal.ZERO, BigDecimal::add).stripTrailingZeros();
        BigDecimal total = itens.stream().map(VendaItem::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        return new Detalhe(comanda.getNumero(), comanda.getVendaId(), comanda.getAbertaEm(), quantidade, total, linhas,
                comanda.getCliente());
    }

    /**
     * Lança vários itens de uma vez na comanda (o pedido do celular), abrindo-a se preciso.
     * Item sem adicionais que já está na comanda só ganha quantidade, para a conta não virar
     * uma lista de "1 Skol" repetidos. Tudo ou nada.
     */
    @Transactional
    public Detalhe lancar(Usuario usuario, int numero, List<ItemLancado> itens) {
        return lancar(usuario, numero, itens, null);
    }

    /** Igual, anotando o nome do cliente (o celular manda quando a comanda é nova). */
    @Transactional
    public Detalhe lancar(Usuario usuario, int numero, List<ItemLancado> itens, String cliente) {
        return lancar(usuario, numero, itens, cliente, null);
    }

    @Transactional
    public Detalhe lancar(Usuario usuario, int numero, List<ItemLancado> itens, String cliente, Long vendaEsperada) {
        validarItensOperacao(itens, ItemLancado::variacaoId, ItemLancado::quantidade,
                "LANCAMENTO", "Escolha o que lançar.");
        List<ItemLancado> validos = itens;
        if (validos.size() > 50 || validos.stream().anyMatch(i -> i.quantidade().compareTo(BigDecimal.valueOf(999)) > 0)) {
            throw new ErroNegocioException("LANCAMENTO_GRANDE", "Pedido grande demais para um lançamento só.");
        }
        if (vendaItemService == null) {
            throw new IllegalStateException("Lancamento indisponivel.");
        }
        Comanda.normalizarCliente(cliente); // nome inválido recusa antes de lançar qualquer coisa
        Comanda comanda;
        if (vendaEsperada == null) {
            comanda = abrirOuRetomar(usuario, numero, cliente);
        } else if (vendaEsperada == 0) {
            Comanda.validarNumero(numero);
            if (comandaRepository.buscarAbertaPorNumero(numero).isPresent()) {
                throw new ErroNegocioException("COMANDA_ALTERADA", "O cartao ja foi aberto. Confira a comanda novamente.");
            }
            comanda = criarComanda(usuario, numero, Comanda.normalizarCliente(cliente));
        } else {
            comanda = comandaObservada(numero, vendaEsperada);
            String nome = Comanda.normalizarCliente(cliente);
            if (nome != null && !Objects.equals(nome, comanda.getCliente())) {
                comanda = trocarCliente(usuario, comanda, nome);
            }
        }
        long vendaId = comanda.getVendaId();
        travarRascunho(vendaId);
        StringBuilder descricao = new StringBuilder();
        for (ItemLancado pedido : validos) {
            Optional<VendaItem> mesmo = itemRepository.listarAtivosPorVenda(vendaId).stream()
                    .filter(i -> {
                        VariacaoItemCardapio variacao = i.getVariacaoItemCardapio();
                        return variacao != null && variacao.getId() == pedido.variacaoId();
                    })
                    .filter(i -> {
                        if (i.isComposicaoMultipla()) {
                            return false;
                        }
                        String observacao = i.getObservacao();
                        return observacao == null || observacao.isBlank();
                    })
                    .filter(i -> modificadorRepository == null || modificadorRepository.listarPorItem(i.getId()).isEmpty())
                    .findFirst();
            VendaItem item;
            if (mesmo.isPresent()) {
                item = vendaItemService.editarItemRascunho(usuario, vendaId, mesmo.get().getId(), pedido.variacaoId(),
                        mesmo.get().getQuantidade().add(pedido.quantidade()), null, null, List.of(), null, List.of());
            } else {
                item = vendaItemService.adicionarItem(usuario, vendaId, pedido.variacaoId(), pedido.quantidade(), null);
            }
            if (descricao.length() > 0) descricao.append(", ");
            descricao.append(pedido.quantidade().stripTrailingZeros().toPlainString()).append(" x ").append(item.getNomeItemSnapshot());
        }
        logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "COMANDA_ITENS_LANCADOS",
                "Comanda " + numero + ": " + descricao + " (por " + nomeDe(usuario) + ")."));
        if (cozinha != null) {
            itemRepository.flush();
            cozinha.enviar(usuario, vendaId);
        }
        return detalhar(comanda);
    }

    public record ItemRetirado(long itemId, BigDecimal quantidade,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            BigDecimal quantidadeEsperada) {
        public ItemRetirado(long itemId, BigDecimal quantidade) {
            this(itemId, quantidade, null);
        }
    }

    public record Retirada(int numero, int itensRetirados, BigDecimal valor, boolean comandaFechada) {}

    /**
     * Tira itens já lançados numa comanda: lançado errado, cliente desistiu, quebrou.
     * O item pode já ter sido servido, então só quem cuida do financeiro tira (ou o gerente
     * autoriza com a senha), e o motivo vai para o log. Sem itens, a comanda fecha.
     */
    @Transactional
    public Retirada retirar(Usuario operador, Usuario autorizador, int numero, List<ItemRetirado> itens, String motivo) {
        return retirar(operador, autorizador, numero, itens, motivo, null);
    }

    @Transactional
    public Retirada retirar(Usuario operador, Usuario autorizador, int numero, List<ItemRetirado> itens,
                            String motivo, Long vendaEsperadaId) {
        Usuario responsavel = responsavelRetirada(operador, autorizador);
        String motivoLimpo = motivo == null ? "" : motivo.trim().replaceAll("\\s+", " ");
        if (motivoLimpo.length() < 3) {
            throw new ErroNegocioException("RETIRADA_SEM_MOTIVO", "Diga o motivo de tirar o item.");
        }
        if (motivoLimpo.length() > 200) {
            motivoLimpo = motivoLimpo.substring(0, 200);
        }
        validarItensOperacao(itens, ItemRetirado::itemId, ItemRetirado::quantidade,
                "RETIRADA", "Escolha o que tirar.");
        Comanda comanda = comandaRepository.buscarAbertaPorNumero(numero)
                .orElseThrow(() -> new ErroNegocioException("COMANDA_NAO_ENCONTRADA", "Nao ha comanda aberta com o numero " + numero + "."));
        long vendaId = comanda.getVendaId();
        if (vendaEsperadaId != null && vendaEsperadaId != vendaId) {
            throw new ErroNegocioException("COMANDA_ALTERADA", "A comanda pertence a outra venda. Atualize antes de retirar.");
        }
        Venda venda = travarRascunho(vendaId);
        if (vendaItemService == null) {
            throw new IllegalStateException("Retirada de itens indisponivel.");
        }

        BigDecimal valor = BigDecimal.ZERO;
        int retirados = 0;
        StringBuilder descricao = new StringBuilder();
        for (ItemRetirado pedido : itens) {
            BigDecimal quantidade = pedido.quantidade();
            VendaItem item = itemRepository.buscarPorId(pedido.itemId())
                    .filter(i -> i.getVenda().getId() == vendaId && i.getStatus() == model.StatusVendaItem.ATIVO)
                    .orElseThrow(() -> new ErroNegocioException("ITEM_VENDA_NAO_ENCONTRADO", "Item não encontrado nesta comanda."));
            conferirQuantidadeObservada(pedido.quantidadeEsperada(), item);
            int comparacao = quantidade.compareTo(item.getQuantidade());
            if (comparacao > 0) {
                throw new ErroNegocioException("RETIRADA_QUANTIDADE", "Só há " + item.getQuantidade().stripTrailingZeros().toPlainString()
                        + " de " + item.getNomeItemSnapshot() + " na comanda.");
            }
            BigDecimal parte = item.getSubtotal().multiply(quantidade)
                    .divide(item.getQuantidade(), 2, RoundingMode.HALF_UP);
            String nome = item.getNomeItemSnapshot();
            if (comparacao == 0) {
                vendaItemService.removerItemRascunho(operador, vendaId, item.getId());
            } else {
                boolean temAdicionais = item.isComposicaoMultipla()
                        || (modificadorRepository != null && !modificadorRepository.listarPorItem(item.getId()).isEmpty());
                if (temAdicionais) {
                    throw new ErroNegocioException("RETIRADA_ITEM_INTEIRO",
                            nome + " tem adicionais: tire o item inteiro.");
                }
                item.reduzirQuantidadeRascunhoSemReprecificar(quantidade);
                itemRepository.salvar(item);
            }
            valor = valor.add(parte);
            retirados++;
            if (descricao.length() > 0) descricao.append(", ");
            descricao.append(quantidade.stripTrailingZeros().toPlainString()).append(" x ").append(nome);
        }

        if (cozinha != null) {
            // A cozinha consulta via JDBC; precisa enxergar reduções e remoções ainda pendentes no JPA.
            itemRepository.flush();
            cozinha.cancelarExcedente(operador, vendaId);
        }
        boolean vazia = itemRepository.listarAtivosPorVenda(vendaId).isEmpty();
        if (vazia) {
            cancelarComandaEVendaVazias(responsavel, comanda, venda, "Comanda encerrada apos retirada dos itens.");
        }
        String quem = responsavel == operador
                ? nomeDe(operador)
                : nomeDe(operador) + ", autorizado por " + nomeDe(responsavel);
        logRepository.salvar(new LogAcao(0, responsavel == null ? null : responsavel.getRu(), "COMANDA_ITEM_RETIRADO",
                "Comanda " + numero + ": tirou " + descricao + " (R$ " + valor.setScale(2, RoundingMode.HALF_UP).toPlainString()
                        + "). Motivo: " + motivoLimpo + ". Por " + quem + (vazia ? ". Comanda fechada vazia." : ".")));
        return new Retirada(numero, retirados, valor.setScale(2, RoundingMode.HALF_UP), vazia);
    }

    /** Quem tira o item: a própria operadora, se cuida do financeiro, ou o gerente que autorizou. */
    static Usuario responsavelRetirada(Usuario operador, Usuario autorizador) {
        if (podeTirarItem(operador)) {
            return operador;
        }
        if (autorizador != null && autorizador.isAtivo() && podeTirarItem(autorizador)) {
            return autorizador;
        }
        throw new SecurityException(autorizador == null
                ? "Tirar item da comanda precisa do login do gerente."
                : "Quem autorizou não pode tirar itens da comanda.");
    }

    public static boolean podeTirarItem(Usuario usuario) {
        if (usuario == null) {
            return false;
        }
        var classe = usuario.getClasse();
        return classe != null && classe.possuiPermissao(Permissao.VER_FINANCAS);
    }

    private static String nomeDe(Usuario usuario) {
        return usuario == null ? "sistema" : usuario.getNomeCompleto();
    }

    /** A venda é de uma comanda que ainda não foi paga? */
    @Transactional(readOnly = true)
    public boolean vendaDeComandaAberta(long vendaId) {
        return comandaRepository.buscarPorVendaId(vendaId).filter(comanda -> comanda.isAberta()).isPresent();
    }

    /** Fica no log quem encerrou o caixa deixando comandas sem pagar. */
    @Transactional
    public void registrarEncerramentoComAbertas(Usuario usuario, int numeroCaixa, List<Resumo> abertas) {
        if (abertas == null || abertas.isEmpty()) return;
        BigDecimal total = abertas.stream()
                .map(resumo -> resumo.total())
                .reduce(BigDecimal.ZERO, (acumulado, valor) -> acumulado.add(valor));
        logRepository.salvar(new LogAcao(0, usuario == null ? null : usuario.getRu(), "CAIXA_ENCERRADO_COM_COMANDAS",
                "Caixa " + numeroCaixa + " encerrado com " + abertas.size() + " comanda(s) aberta(s): "
                        + abertas.stream().map(r -> String.valueOf(r.numero())).collect(Collectors.joining(", "))
                        + " (R$ " + total.setScale(2, RoundingMode.HALF_UP).toPlainString() + ")."));
    }

    /** Texto do aviso de comandas abertas, usado ao encerrar o caixa. */
    public static String avisoComandasAbertas(List<Resumo> abertas) {
        BigDecimal total = abertas.stream()
                .map(resumo -> resumo.total())
                .reduce(BigDecimal.ZERO, (acumulado, valor) -> acumulado.add(valor));
        String numeros = abertas.stream().map(r -> String.valueOf(r.numero())).collect(Collectors.joining(", "));
        return (abertas.size() == 1 ? "A comanda " + numeros + " está aberta" : "As comandas " + numeros + " estão abertas")
                + ", somando R$ " + total.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',')
                + ". Receba antes de encerrar, ou confirme que elas ficam abertas.";
    }

    /** Exige a venda bloqueada na transação corrente; nunca cancela conta com consumo. */
    private void cancelarComandaEVendaVazias(Usuario usuario, Comanda comanda, Venda venda, String motivo) {
        if (comanda.getVendaId() != venda.getId() || !comanda.isAberta()) {
            throw new ErroNegocioException("COMANDA_NAO_ENCONTRADA", "A comanda nao esta mais aberta.");
        }
        if (!itemRepository.listarAtivosPorVenda(venda.getId()).isEmpty()) {
            throw new ErroNegocioException("COMANDA_COM_ITENS", "A comanda " + comanda.getNumero() + " tem itens. Tire os itens antes de excluir.");
        }
        LocalDateTime agora = LocalDateTime.now(clock);
        venda.cancelarRascunhoVazio(usuario == null ? null : usuario.getRu(), motivo, agora);
        vendaRepository.salvar(venda);
        comanda.cancelar(agora);
        comandaRepository.salvar(comanda);
    }

    /** Valida todo o pedido antes de abrir, bloquear ou alterar qualquer conta. */
    /** A selecao de um terminal desatualizado nao pode alterar a conta de novo. */
    private static void conferirQuantidadeObservada(BigDecimal esperada, VendaItem item) {
        if (esperada != null && esperada.compareTo(item.getQuantidade()) != 0) {
            throw new ErroNegocioException("COMANDA_ITEM_ALTERADO",
                    "A quantidade de " + item.getNomeItemSnapshot() + " mudou em outro terminal. Confira o pedido novamente.");
        }
    }

    private static <T> void validarItensOperacao(List<T> itens,
                                               java.util.function.ToLongFunction<T> id,
                                               java.util.function.Function<T, BigDecimal> quantidade,
                                               String operacao, String mensagemVazia) {
        if (itens == null || itens.isEmpty()) {
            throw new ErroNegocioException(operacao + "_VAZIA", mensagemVazia);
        }
        java.util.Set<Long> vistos = new java.util.HashSet<>();
        for (T item : itens) {
            if (item == null || id.applyAsLong(item) <= 0) {
                throw new ErroNegocioException(operacao + "_ITEM_INVALIDO", "Informe um item valido.");
            }
            BigDecimal q = quantidade.apply(item);
            if (q == null || q.signum() <= 0
                    || q.stripTrailingZeros().scale() > VendaItem.ESCALA_QUANTIDADE) {
                throw new ErroNegocioException(operacao + "_QUANTIDADE", "Quantidade invalida: use um valor positivo com ate seis casas decimais.");
            }
            if (!vistos.add(id.applyAsLong(item))) {
                throw new ErroNegocioException(operacao + "_ITEM_DUPLICADO", "Informe cada item apenas uma vez.");
            }
        }
    }

    private Comanda comandaObservada(int numero, Long vendaEsperada) {
        Comanda comanda = comandaRepository.buscarAbertaPorNumero(numero)
                .orElseThrow(() -> new ErroNegocioException("COMANDA_NAO_ENCONTRADA", "Nao ha comanda aberta com o numero " + numero + "."));
        if (vendaEsperada != null && vendaEsperada != comanda.getVendaId()) {
            throw new ErroNegocioException("COMANDA_ALTERADA", "O cartao pertence a outra venda. Confira a comanda novamente.");
        }
        return comanda;
    }

    private Venda travarRascunho(long vendaId) {
        Venda venda = vendaRepository.buscarPorIdComLock(vendaId)
                .orElseThrow(() -> new ErroNegocioException("VENDA_NAO_ENCONTRADA", "Venda nao encontrada."));
        try {
            venda.exigirRascunho();
        } catch (IllegalStateException e) {
            throw new ErroNegocioException("VENDA_NAO_ESTA_EM_RASCUNHO", "Esta conta já foi paga ou cancelada.");
        }
        return venda;
    }

    public Optional<Venda> vendaDa(Comanda comanda) {
        return vendaRepository.buscarPorId(comanda.getVendaId());
    }
}