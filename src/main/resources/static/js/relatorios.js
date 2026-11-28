/* Relatório do dia e do mês. Os números vêm prontos do servidor; aqui só se monta a página. */
let modoRelatorio = 'dia';
let versaoRelatorio = 0;

const moedaRel = valor => new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' }).format(Number(valor || 0));
const numeroRel = valor => String(Number(valor || 0)).replace('.', ',');
const doisDigitos = n => String(n).padStart(2, '0');

function hojeLocal() {
  const d = new Date();
  return `${d.getFullYear()}-${doisDigitos(d.getMonth() + 1)}-${doisDigitos(d.getDate())}`;
}

// Alterna entre relatório diário, mensal e curva ABC, exibindo os filtros correspondentes.
function escolherModoRelatorio(modo) {
  modoRelatorio = modo;
  ['dia','mes','abc'].forEach(tipo => {
    const botao = document.getElementById('rel-modo-' + tipo);
    botao.classList.toggle('pdv-novo-aba--ativa', tipo === modo);
    botao.setAttribute('aria-pressed', String(tipo === modo));
  });
  document.getElementById('rel-data').hidden = modo !== 'dia';
  document.getElementById('rel-mes').hidden = modo !== 'mes';
  document.getElementById('rel-abc-filtros').hidden = modo !== 'abc';
  document.getElementById('rel-abc').hidden = modo !== 'abc';
  document.getElementById('rel-grade').hidden = modo === 'abc';
  document.querySelectorAll('[aria-label="Anterior"], [aria-label="Próximo"]').forEach(b => { b.hidden = modo === 'abc'; });
  document.getElementById('rel-bloco-horas').hidden = modo !== 'dia';
  document.getElementById('rel-bloco-operadores').hidden = modo !== 'dia';
  document.getElementById('rel-bloco-dias').hidden = modo !== 'mes';
  carregarRelatorio();
}

function andarRelatorio(passo) {
  if (modoRelatorio === 'dia') {
    const campo = document.getElementById('rel-data');
    const [a, m, d] = campo.value.split('-').map(Number);
    const data = new Date(a, m - 1, d + passo);
    campo.value = `${data.getFullYear()}-${doisDigitos(data.getMonth() + 1)}-${doisDigitos(data.getDate())}`;
  } else {
    const campo = document.getElementById('rel-mes');
    const [a, m] = campo.value.split('-').map(Number);
    const data = new Date(a, m - 1 + passo, 1);
    campo.value = `${data.getFullYear()}-${doisDigitos(data.getMonth() + 1)}`;
  }
  carregarRelatorio();
}

// Solicita os números ao servidor para o modo e período selecionados.
async function carregarRelatorio() {
  const versao = ++versaoRelatorio;
  const modo = modoRelatorio;
  const alerta = document.getElementById('alert-relatorio');
  const cards = document.getElementById('rel-cards');
  const imprimir = document.getElementById('btn-imprimir-relatorio');
  alerta.className = 'alert-modal';
  alerta.textContent = 'Carregando relatório…';
  imprimir.disabled = true;
  cards.setAttribute('aria-busy', 'true');
  cards.replaceChildren();
  document.getElementById('rel-titulo').textContent = '';
  document.getElementById('rel-grade').hidden = true;
  document.getElementById('rel-abc').hidden = true;
  const url = modo === 'dia'
    ? `/api/relatorios/dia?data=${encodeURIComponent(document.getElementById('rel-data').value)}`
    : modo === 'mes'
      ? `/api/relatorios/mes?mes=${encodeURIComponent(document.getElementById('rel-mes').value)}`
      : `/api/relatorios/abc?inicio=${encodeURIComponent(document.getElementById('rel-abc-inicio').value)}`
        + `&fim=${encodeURIComponent(document.getElementById('rel-abc-fim').value)}`
        + `&criterio=${encodeURIComponent(document.getElementById('rel-abc-criterio').value)}`;
  try {
    const resp = await fetch(url);
    if (!resp.ok) throw new Error(await safeReadErrorMessage(resp, 'Não foi possível montar o relatório.'));
    const dados = await resp.json();
    if (versao !== versaoRelatorio) return;
    if (modo === 'abc') renderAbc(dados);
    else renderRelatorio(dados);
    document.getElementById('rel-grade').hidden = modo === 'abc';
    document.getElementById('rel-abc').hidden = modo !== 'abc';
    imprimir.disabled = false;
    alerta.textContent = '';
  } catch (error) {
    if (versao !== versaoRelatorio) return;
    cards.replaceChildren();
    document.getElementById('rel-titulo').textContent = '';
    alerta.textContent = error.message;
    alerta.className = 'alert-modal error';
  } finally {
    if (versao === versaoRelatorio) cards.setAttribute('aria-busy', 'false');
  }
}

function tabela(cabecalhos, linhas, numericas = []) {
  if (!linhas.length) return '<p class="inline-note">Nada neste período.</p>';
  const th = cabecalhos.map((c, i) => `<th class="${numericas.includes(i) ? 'num' : ''}">${escapeHtml(c)}</th>`).join('');
  const tr = linhas.map(l => '<tr>' + l.map((c, i) => `<td class="${numericas.includes(i) ? 'num' : ''}">${c}</td>`).join('') + '</tr>').join('');
  return `<div class="resumo-operadores-rolagem"><table class="resumo-operadores"><thead><tr>${th}</tr></thead><tbody>${tr}</tbody></table></div>`;
}

function renderRelatorio(dados) {
  const r = dados.resumo;
  const titulo = modoRelatorio === 'dia'
    ? new Date(dados.data + 'T12:00:00').toLocaleDateString('pt-BR', { weekday: 'long', day: '2-digit', month: 'long', year: 'numeric' })
    : new Date(dados.mes + '-15T12:00:00').toLocaleDateString('pt-BR', { month: 'long', year: 'numeric' });
  document.getElementById('rel-titulo').textContent = titulo.charAt(0).toUpperCase() + titulo.slice(1);

  const vendidoItens = Number(r.margemEstimada) + Number(r.custoEstimado);
  const percentualMargem = vendidoItens > 0 ? Math.round(Number(r.margemEstimada) / vendidoItens * 100) : 0;
  const validas = r.vendas - r.cancelamentos;
  const cards = [
    ['Faturamento', moedaRel(r.liquido), r.cancelado > 0 ? `já sem ${moedaRel(r.cancelado)} cancelados` : 'vendas menos cancelamentos'],
    ['Vendas', String(validas), r.cancelamentos > 0 ? `${r.cancelamentos} cancelada${r.cancelamentos === 1 ? '' : 's'}` : 'nenhuma cancelada'],
    ['Ticket médio', moedaRel(r.ticketMedio), 'por venda'],
    ['Margem estimada', moedaRel(r.margemEstimada), `${percentualMargem}% do vendido, pelo custo médio`],
    ['Descontos', moedaRel(r.descontos), 'dados no caixa'],
    ['Comandas pagas', String(r.comandasPagas), 'consumo na loja']
  ];
  document.getElementById('rel-cards').innerHTML = cards.map(([rotulo, valor, detalhe]) => `
    <div class="relatorio-card"><span>${escapeHtml(rotulo)}</span><strong>${escapeHtml(valor)}</strong><small>${escapeHtml(detalhe)}</small></div>`).join('');

  document.getElementById('rel-formas').innerHTML = tabela(['Forma', 'Valor'],
    dados.porForma.map(f => [escapeHtml(f.rotulo), moedaRel(f.valor)]), [1]);

  document.getElementById('rel-extras').innerHTML = tabela(['', 'Valor'], [
    ['Vendido', moedaRel(r.bruto)],
    ['Cancelado (devolvido)', r.cancelado > 0 ? '-' + moedaRel(r.cancelado) : moedaRel(0)],
    ['Sangrias', moedaRel(r.sangrias)],
    ['Suprimentos', moedaRel(r.suprimentos)]
  ], [1]);

  if (modoRelatorio === 'dia') {
    const maior = Math.max(1, ...dados.porHora.map(h => Number(h.valor)));
    document.getElementById('rel-horas').innerHTML = dados.porHora.length
      ? dados.porHora.map(h => `<div class="relatorio-hora"><span>${doisDigitos(h.hora)}h</span>
          <div class="relatorio-barra"><i style="width:${Math.round(Number(h.valor) / maior * 100)}%"></i></div>
          <span>${h.vendas} · ${moedaRel(h.valor)}</span></div>`).join('')
      : '<p class="inline-note">Nada neste período.</p>';
    document.getElementById('rel-operadores').innerHTML = tabela(
      ['Operador', 'Vendas', 'Vendido', 'Dinheiro', 'Pix e cartões', 'Cancelou', 'Sangrias'],
      dados.porOperador.map(o => [escapeHtml(o.operador), o.vendas, moedaRel(o.vendido), moedaRel(o.dinheiro), moedaRel(o.pixECartoes),
        o.cancelamentos > 0 ? `${o.cancelamentos} · ${moedaRel(o.cancelado)}` : '—', Number(o.sangrias) > 0 ? moedaRel(o.sangrias) : '—']),
      [1, 2, 3, 4, 5, 6]);
  } else {
    document.getElementById('rel-dias').innerHTML = tabela(['Dia', 'Vendas', 'Faturamento'],
      dados.dias.map(d => [new Date(d.data + 'T12:00:00').toLocaleDateString('pt-BR', { weekday: 'short', day: '2-digit', month: '2-digit' }),
        d.vendas, moedaRel(d.liquido)]), [1, 2]);
  }

  document.getElementById('rel-produtos').innerHTML = tabela(['Produto', 'Quantidade', 'Vendido', 'Margem estimada'],
    dados.produtos.slice(0, 30).map(p => {
      const margem = Number(p.valor) - Number(p.custo);
      return [escapeHtml(p.nome), numeroRel(p.quantidade), moedaRel(p.valor), Number(p.custo) > 0 ? moedaRel(margem) : '—'];
    }), [1, 2, 3]);
}

const formatoDataRel = iso => new Date(iso + 'T12:00:00').toLocaleDateString('pt-BR', { day: '2-digit', month: '2-digit', year: 'numeric' });

function renderAbc(abc) {
  const porMargem = abc.criterio === 'margem';
  document.getElementById('rel-titulo').textContent =
    `Curva ABC de ${formatoDataRel(abc.inicio)} a ${formatoDataRel(abc.fim)} (${abc.dias} dias), por ${porMargem ? 'margem' : 'faturamento'}`;
  const qtd = abc.produtosPorClasse;
  const pct = abc.percentualPorClasse;
  const plural = n => `${n} produto${n === 1 ? '' : 's'}`;
  document.getElementById('rel-cards').innerHTML = [
    ['Classe A', plural(qtd.A), `${numeroRel(pct.A)}% ${porMargem ? 'da margem' : 'do faturamento'} · nunca deixe faltar`],
    ['Classe B', plural(qtd.B), `${numeroRel(pct.B)}% · acompanhe`],
    ['Classe C', plural(qtd.C), `${numeroRel(pct.C)}% · compre pouco`],
    [porMargem ? 'Margem no período' : 'Faturamento no período', moedaRel(abc.total), 'base da curva']
  ].map(([rotulo, valor, detalhe]) => `
    <div class="relatorio-card"><span>${escapeHtml(rotulo)}</span><strong>${escapeHtml(valor)}</strong><small>${escapeHtml(detalhe)}</small></div>`).join('');
  document.getElementById('rel-abc-explica').textContent = 'A curva ordena os produtos do que mais pesa para o que menos pesa. '
    + 'A: os poucos que somam 80%. B: até 95%. C: o resto. "Dura" é o estoque de agora dividido pela média de venda por dia no período, '
    + 'contando o fardo pelas latas.';
  document.getElementById('rel-abc-tabela').innerHTML = tabela(
    ['Classe', 'Produto', 'Vendido', 'Margem', '%', '% acumulado', 'Estoque', 'Dura'],
    abc.linhas.map(l => [
      `<span class="abc-classe abc-classe--${escapeHtml(l.classe)}">${escapeHtml(l.classe)}</span>`,
      escapeHtml(l.nome), moedaRel(l.valor), moedaRel(l.margem), `${numeroRel(l.percentual)}%`, `${numeroRel(l.acumulado)}%`,
      l.estoqueAtual == null ? '—' : numeroRel(l.estoqueAtual),
      l.coberturaDias == null ? '—' : `<span class="${Number(l.coberturaDias) < 7 ? 'abc-pouco' : ''}">${numeroRel(l.coberturaDias)} dias</span>`
    ]), [2, 3, 4, 5, 6, 7]);
}

document.addEventListener('DOMContentLoaded', () => {
  const hoje = hojeLocal();
  document.getElementById('rel-data').value = hoje;
  document.getElementById('rel-mes').value = hoje.slice(0, 7);
  const [a, m, d] = hoje.split('-').map(Number);
  const inicio = new Date(a, m - 1, d - 29);
  document.getElementById('rel-abc-inicio').value = `${inicio.getFullYear()}-${doisDigitos(inicio.getMonth() + 1)}-${doisDigitos(inicio.getDate())}`;
  document.getElementById('rel-abc-fim').value = hoje;
  carregarRelatorio();
});
