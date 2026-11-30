/* Comandas abertas: o que cada mesa já consumiu, ao vivo, e o atalho para cobrar no caixa. */
(() => {
'use strict';

let comandas = [];
let selecionada = null;
let vendaSelecionada = null;
let detalheConfirmado = null;
let detalheVersao = 0;
let atualizador = null;
let busca = '';
let filtro = 'all';
let ordem = 'numero';
let modo = 'cards';
let pagina = 1;
const TAMANHO_PAGINA = 24;
let listaVersao = 0;
let detalheAtual = null;
let nomeEditado = false; // quem está digitando o nome não perde o texto na atualização automática
let escolhaCaixa = null;
let consultandoCaixas = false;
let cancelandoVenda = null;
let historicoVersao = 0;
let historicoFiltro = null;
let historicoPagina = 0;

// Apoio próprio: esta tela não carrega o caixas.js, onde ficam os do caixa.
const escapeHtml = texto => String(texto ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
function mostrarAlert(id, mensagem, tipo) {
  const el = document.getElementById(id);
  if (el) { el.textContent = mensagem; el.className = `alert-modal ${tipo}`; }
}
function limparAlert(id) {
  const el = document.getElementById(id);
  if (el) { el.textContent = ''; el.className = 'alert-modal'; }
}
async function lerErro(resp, padrao) {
  try { const corpo = await resp.json(); return corpo.erro || corpo.mensagem || padrao; } catch { return padrao; }
}

// Nome de variação que não diz nada (item de uma variação só).
const VARIACOES_GENERICAS = new Set(['unidade', 'padrão', 'padrao', 'única', 'unica', 'normal']);
const semAcento = texto => String(texto || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
const moeda = valor => Number(valor || 0).toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
const quantidade = q => String(Number(q)).replace('.', ',');

function minutosAberta(abertaEm, agora = Date.now()) {
  const ms = agora - new Date(abertaEm).getTime();
  return Number.isFinite(ms) ? Math.max(0, Math.floor(ms / 60000)) : null;
}
function formatarMinutos(minutos) {
  if (minutos === null) return '—';
  if (minutos < 60) return `${minutos} min`;
  return `${Math.floor(minutos / 60)} h ${String(minutos % 60).padStart(2, '0')} min`;
}
function tempoAberta(abertaEm) {
  const minutos = minutosAberta(abertaEm);
  if (minutos === null) return 'tempo indisponível';
  if (minutos < 1) return 'agora há pouco';
  if (minutos < 60) return `há ${minutos} min`;
  return `há ${Math.floor(minutos / 60)} h ${String(minutos % 60).padStart(2, '0')} min`;
}

async function stockOSMount_comandas() {
  if (typeof paginaAtual === 'function' && paginaAtual() !== 'comandas') return;
  const secaoHistorico = document.getElementById('comandas-historico');
  if (secaoHistorico) secaoHistorico.hidden = !(typeof temPermissao === 'function' && temPermissao(PERMISSOES.VER_FINANCAS));
  await carregarComandas();
  if (!atualizador && document.getElementById('comandas-grade')) atualizador = setInterval(() => {
    if (!document.hidden && document.getElementById('comandas-grade')) carregarComandas();
  }, 10000);
}

function estadoLista(estado, mensagem) {
  const el = document.getElementById('comandas-live');
  if (el) el.dataset.state = estado;
  const texto = document.getElementById('comandas-live-text');
  if (texto && texto.textContent !== mensagem) texto.textContent = mensagem;
}

async function carregarComandas() {
  const versao = ++listaVersao;
  try {
    const resp = await fetch('/api/comandas');
    if (!resp.ok) throw new Error(await lerErro(resp, 'Não foi possível carregar as comandas.'));
    const dados = await resp.json();
    if (versao !== listaVersao) return;
    if (!Array.isArray(dados)) throw new Error('Resposta de comandas inválida.');
    comandas = dados.sort((a, b) => a.numero - b.numero);
    estadoLista('ready', 'Atualização automática · 10 s');
    limparAlert('alert-comandas');
    renderResumo();
    renderGrade();
    if (selecionada && !comandas.some(c => c.numero === selecionada && Number(c.vendaId) === vendaSelecionada)) {
      selecionada = null;
      vendaSelecionada = null;
      detalheVersao++;
      nomeEditado = false;
      mostrarDetalhe(null);
      renderGrade();
      mostrarAlert('alert-comandas', 'O atendimento selecionado foi encerrado ou o cartão foi reutilizado. Selecione novamente.', 'info');
    } else if (selecionada) {
      await carregarDetalhe(selecionada);
    }
    if (versao !== listaVersao) return;
    document.getElementById('comandas-atualizado').textContent =
      'Atualizado às ' + new Date().toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  } catch (error) {
    if (versao !== listaVersao) return;
    estadoLista('error', 'Atualização falhou · tente Atualizar');
    mostrarAlert('alert-comandas', error.message, 'error');
  }
}

// Ícones estáticos: nenhum valor de cliente é interpolado em SVG.
const metricIcon = name => {
  const shapes = {
    ticket: '<rect x="3" y="6" width="18" height="12" rx="2"/><path d="M15 6v3m0 3v1m0 3v2"/>',
    wallet: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M21 10h-6a2 2 0 0 0 0 4h6"/>',
    box: '<path d="m12 3 9 5-9 5-9-5 9-5zM3 8v8l9 5 9-5V8M12 13v8"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    receipt: '<path d="M6 3h12v18l-3-2-3 2-3-2-3 2zM9 8h6M9 12h6M9 16h3"/>',
    coins: '<ellipse cx="9" cy="7" rx="5" ry="2.5"/><path d="M4 7v4c0 1.4 2.2 2.5 5 2.5M4 11v4c0 1.4 2.2 2.5 5 2.5"/><ellipse cx="15" cy="13" rx="5" ry="2.5"/><path d="M10 13v4c0 1.4 2.2 2.5 5 2.5s5-1.1 5-2.5v-4"/>',
    arrow: '<path d="M4 12h15m-6-6 6 6-6 6"/>'
  };
  return '<svg aria-hidden="true" focusable="false" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">' + (shapes[name] || '') + '</svg>';
};
function renderResumo() {
  const total = comandas.reduce((soma, c) => soma + Number(c.total || 0), 0);
  const vazias = comandas.filter(c => Number(c.itens) === 0).length;
  const itens = comandas.reduce((soma, c) => soma + Number(c.itens || 0), 0);
  const maisAntiga = comandas.reduce((antiga, c) => (!antiga || new Date(c.abertaEm) < new Date(antiga.abertaEm) ? c : antiga), null);
  document.getElementById('comandas-resumo').innerHTML = [
    { icon: 'ticket', label: 'Abertas', value: comandas.length, sub: (comandas.length - vazias) + ' com consumo · ' + vazias + ' vazias' },
    { icon: 'wallet', label: 'Em aberto', value: moeda(total), sub: 'a receber quando pagarem' },
    { icon: 'box', label: 'Itens lançados', value: quantidade(itens), sub: 'em todas as comandas abertas' },
    { icon: 'clock', label: 'Mais antiga', value: maisAntiga ? `Comanda ${maisAntiga.numero}` : '—', sub: maisAntiga ? (maisAntiga.cliente ? maisAntiga.cliente + ' · ' : '') + 'aberta ' + tempoAberta(maisAntiga.abertaEm) : 'nenhuma aberta' }
  ].map((card, index) => `
    <div class="page-summary-card comandas-metric" data-metric="${index}">
      <div class="comandas-metric-head"><div class="page-summary-label">${card.label}</div><span class="comandas-metric-icon" aria-hidden="true">${metricIcon(card.icon)}</span></div>
      <div class="page-summary-value">${escapeHtml(String(card.value))}</div>
      <div class="page-summary-sub">${escapeHtml(card.sub)}</div>
    </div>`).join('');
  const comConsumo = comandas.filter(c => Number(c.itens) > 0);
  const tempos = comandas.map(c => minutosAberta(c.abertaEm)).filter(v => v !== null);
  document.getElementById('comandas-ticket-medio').textContent = comConsumo.length ? moeda(total / comConsumo.length) : '—';
  document.getElementById('comandas-tempo-medio').textContent = tempos.length ? formatarMinutos(Math.round(tempos.reduce((s,v)=>s+v,0)/tempos.length)) : '—';
  document.getElementById('comandas-maior-consumo').textContent = comandas.length ? moeda(comandas.reduce((max,c)=>Math.max(max,Number(c.total || 0)),0)) : '—';
}

function atendeFiltro(c, tipo, agora) {
  if (tipo === 'consumo') return Number(c.itens) > 0;
  if (tipo === 'vazias') return Number(c.itens) === 0;
  if (tipo === 'antigas') return (minutosAberta(c.abertaEm, agora) ?? -1) >= 60;
  if (tipo === 'sem-nome') return !String(c.cliente || '').trim();
  return true;
}

function atendeBusca(c, termo) {
  if (!termo) return true;
  const numero = /^(?:c(?:omanda)?\s*#?\s*|#\s*)?(\d+)$/.exec(termo);
  if (numero) return String(c.numero).startsWith(String(Number(numero[1])));
  return termo.split(/\s+/).every(p => semAcento(c.cliente).includes(p) || (/^\d+$/.test(p) && String(c.numero) === String(Number(p))));
}
function compararComandas(a,b) {
  const numero = a.numero - b.numero;
  if (ordem === 'antiga' || ordem === 'recente') {
    const ta = new Date(a.abertaEm).getTime(), tb = new Date(b.abertaEm).getTime();
    if (!Number.isFinite(ta)) return Number.isFinite(tb) ? 1 : numero;
    if (!Number.isFinite(tb)) return -1;
    return (ordem === 'antiga' ? ta-tb : tb-ta) || numero;
  }
  if (ordem === 'maior') return Number(b.total || 0)-Number(a.total || 0) || numero;
  if (ordem === 'menor') return Number(a.total || 0)-Number(b.total || 0) || numero;
  if (ordem === 'cliente') return (!a.cliente - !b.cliente) || String(a.cliente || '').localeCompare(String(b.cliente || ''),'pt-BR',{sensitivity:'base'}) || numero;
  return numero;
}

function renderGrade() {
  const contagem = document.getElementById('comandas-contagem');
  const grade = document.getElementById('comandas-grade');
  const focoAnterior = grade.contains(document.activeElement) ? document.activeElement.dataset.comanda : null;
  const agora = Date.now();
  const termo = semAcento(busca.trim());
  const buscadas = comandas.filter(c => atendeBusca(c, termo));
  for (const el of document.querySelectorAll('[data-comandas-count]')) {
    el.textContent = buscadas.filter(c => atendeFiltro(c, el.dataset.comandasCount, agora)).length;
  }
  const resultados = buscadas.filter(c => atendeFiltro(c, filtro, agora)).sort(compararComandas);
  const totalPaginas = Math.max(1, Math.ceil(resultados.length / TAMANHO_PAGINA));
  pagina = Math.min(Math.max(pagina,1),totalPaginas);
  const inicio = (pagina-1)*TAMANHO_PAGINA;
  const visiveis = resultados.slice(inicio,inicio+TAMANHO_PAGINA);
  grade.dataset.view = modo;
  contagem.textContent = termo || filtro !== 'all' ? `${resultados.length} de ${comandas.length}` : `${comandas.length} aberta${comandas.length === 1 ? '' : 's'}`;
  document.getElementById('comandas-filtrados').textContent = resultados.length
    ? `Exibindo ${inicio+1}–${inicio+visiveis.length} de ${resultados.length} comandas` : 'Nenhuma comanda neste resultado';
  document.getElementById('comandas-limpar').hidden = !termo && filtro === 'all' && ordem === 'numero';
  document.getElementById('comandas-pagination').hidden = totalPaginas === 1;
  document.getElementById('comandas-pagina').textContent = `Página ${pagina} de ${totalPaginas}`;
  document.getElementById('comandas-anterior').disabled = pagina === 1;
  document.getElementById('comandas-proxima').disabled = pagina === totalPaginas;
  if (!visiveis.length) {
    grade.innerHTML = comandas.length ? '<div class="empty">Nenhuma comanda corresponde aos filtros. Limpe os filtros para ver as demais.</div>'
      : '<div class="empty">Nenhuma comanda aberta. Use "+ Nova comanda" para iniciar um atendimento.</div>';
    return;
  }
  grade.innerHTML = visiveis.map(c => `
    <button type="button" class="comanda-cartao${c.numero === selecionada ? ' comanda-cartao--ativa' : ''}" data-comanda="${c.numero}" data-venda="${Number(c.vendaId)}" aria-pressed="${c.numero === selecionada}">
      <span class="comanda-cartao__top"><span class="comanda-cartao__numero"><span class="comanda-card-icon" aria-hidden="true">${metricIcon('receipt')}</span>Comanda ${c.numero}</span><span class="comanda-cartao__status" data-kind="${Number(c.itens) === 0 ? 'empty' : 'active'}">${Number(c.itens) === 0 ? 'Vazia' : 'Aberta'}</span></span>
      <span class="comanda-cartao__cliente">${c.cliente ? escapeHtml(c.cliente) : 'Sem nome'}</span>
      <span class="comanda-cartao__balance"><span class="comanda-balance-icon" aria-hidden="true">${metricIcon('coins')}</span><span class="comanda-balance-copy"><span>Consumo</span><strong class="comanda-cartao__total">${moeda(c.total)}</strong></span></span>
      <span class="comanda-cartao__info"><span class="comanda-info-items">${metricIcon('box')}${quantidade(c.itens)} ${Number(c.itens) === 1 ? 'item' : 'itens'}</span><span class="comanda-cartao__age" data-old="${(minutosAberta(c.abertaEm, agora) ?? -1) >= 60}">${metricIcon('clock')}${tempoAberta(c.abertaEm)}</span><span class="comanda-cartao__arrow" aria-hidden="true">${metricIcon('arrow')}</span></span>
    </button>`).join('');
  if (focoAnterior) [...grade.querySelectorAll('[data-comanda]')].find(card => card.dataset.comanda === focoAnterior)?.focus({ preventScroll: true });
}

// Consulta os itens e valores da comanda selecionada.
async function carregarDetalhe(numero) {
  const versao = ++detalheVersao;
  try {
    const resp = await fetch(`/api/comandas/${numero}`);
    if (numero !== selecionada || versao !== detalheVersao) return;
    if (!resp.ok) {
      const mensagem = await lerErro(resp, 'Não foi possível carregar esta comanda.');
      if (numero !== selecionada || versao !== detalheVersao) return;
      mostrarDetalhe(null);
      mostrarAlert('alert-comandas', mensagem, 'error');
      return;
    }
    const detalhe = await resp.json();
    if (numero !== selecionada || versao !== detalheVersao) return;
    if (Number(detalhe.vendaId) !== vendaSelecionada || Number(detalhe.numero) !== numero) {
      selecionada = null;
      vendaSelecionada = null;
      nomeEditado = false;
      mostrarDetalhe(null);
      renderGrade();
      mostrarAlert('alert-comandas', 'O cartão foi reutilizado. Selecione novamente antes de continuar.', 'error');
      return;
    }
    mostrarDetalhe(detalhe);
  } catch (error) {
    if (numero !== selecionada || versao !== detalheVersao) return;
    mostrarDetalhe(null);
    mostrarAlert('alert-comandas', 'Não foi possível carregar esta comanda.', 'error');
  }
}

function mostrarDetalhe(detalhe) {
  if (detalhe && detalheAtual && Number(detalhe.vendaId) !== Number(detalheAtual.vendaId)) {
    nomeEditado = false;
    document.getElementById('comandas-nome-input').value = detalhe.cliente || '';
    mostrarAlert('alert-comandas', 'O cartão foi reutilizado. Confira o novo cliente antes de editar.', 'error');
  }
  detalheAtual = detalhe;
  detalheConfirmado = detalhe ? Number(detalhe.numero) : null;
  const invalido = !detalhe || detalheConfirmado !== selecionada || Number(detalhe?.vendaId) !== vendaSelecionada;
  document.getElementById('btn-cobrar-comanda').disabled = invalido || consultandoCaixas || cancelandoVenda !== null;
  const lancar = document.getElementById('btn-lancar-comanda');
  lancar.hidden = !detalhe || Number(detalhe.itens) === 0;
  lancar.disabled = invalido || consultandoCaixas || cancelandoVenda !== null;
  const cancelar = document.getElementById('btn-cancelar-comanda-vazia');
  cancelar.hidden = !detalhe || Number(detalhe.itens) !== 0;
  cancelar.disabled = invalido || consultandoCaixas || cancelandoVenda !== null;
  document.getElementById('comandas-detalhe-vazio').hidden = !!detalhe;
  document.getElementById('comandas-detalhe-conteudo').hidden = !detalhe;
  if (!detalhe) return;
  document.getElementById('comandas-detalhe-titulo').textContent = `Comanda ${detalhe.numero}`;
  const status = document.querySelector('#comandas-detalhe-conteudo .comanda-cartao__status');
  status.dataset.kind = Number(detalhe.itens) === 0 ? 'empty' : 'active';
  status.textContent = Number(detalhe.itens) === 0 ? 'Vazia' : 'Aberta';
  document.getElementById('comandas-acao-pdv').textContent = Number(detalhe.itens) === 0 ? 'Lançar no caixa' : 'Cobrar ' + moeda(detalhe.total) + ' no caixa';
  document.getElementById('comandas-detalhe-cliente').textContent = detalhe.cliente || 'Sem nome';
  const campoNome = document.getElementById('comandas-nome-input');
  if (!nomeEditado && document.activeElement !== campoNome) campoNome.value = detalhe.cliente || '';
  document.getElementById('comandas-detalhe-total').textContent = moeda(detalhe.total);
  const hora = new Date(detalhe.abertaEm).toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' });
  document.getElementById('comandas-detalhe-info').textContent = `Aberta às ${hora} (${tempoAberta(detalhe.abertaEm)}) · ${quantidade(detalhe.itens)} ${Number(detalhe.itens) === 1 ? 'item' : 'itens'}`;
  const linhas = detalhe.linhas || [];
  document.getElementById('comandas-detail-line-count').textContent = `${linhas.length} ${linhas.length === 1 ? 'linha' : 'linhas'}`;
  document.getElementById('comandas-detalhe-linhas').innerHTML = linhas.length
    ? linhas.map(l => `<li><span class="comandas-line-main"><span class="comandas-line-qty">${escapeHtml(quantidade(l.quantidade))} ×</span><span class="comandas-line-product"><strong>${escapeHtml(l.nome)}</strong>${l.variacao && !VARIACOES_GENERICAS.has(l.variacao.toLowerCase()) ? ` <small>${escapeHtml(l.variacao)}</small>` : ''}</span></span><span class="comandas-line-value">${moeda(l.subtotal)}</span></li>`).join('')
    : '<li class="inline-note">Nada lançado ainda.</li>';
}

async function selecionarComanda(numero, mostrarNoMobile = false, vendaEsperada = null) {
  const venda = Number(vendaEsperada ?? comandas.find(c => c.numero === numero)?.vendaId);
  if (!Number.isSafeInteger(venda) || venda <= 0) return;
  if (numero !== selecionada || venda !== vendaSelecionada) {
    nomeEditado = false;
    mostrarDetalhe(null);
  }
  selecionada = numero;
  vendaSelecionada = venda;
  renderGrade();
  await carregarDetalhe(numero);
  if (mostrarNoMobile && numero === selecionada && document.querySelector('.app.stockos-shell-v2') && window.innerWidth <= 1150 && !document.getElementById('comandas-detalhe-conteudo').hidden) {
    const painel = document.getElementById('comandas-detalhe');
    painel.scrollIntoView({ block: 'start', behavior: 'instant' });
    painel.focus({ preventScroll: true });
  }
}

async function salvarNomeComanda() {
  if (!selecionada || !detalheAtual || Number(detalheAtual.numero) !== selecionada) return;
  const numero = selecionada;
  const vendaEsperada = detalheAtual.vendaId;
  const cliente = document.getElementById('comandas-nome-input').value.trim();
  const botao = document.getElementById('btn-salvar-nome');
  if (botao.disabled) return;
  botao.disabled = true;
  try {
    const resp = await fetch(`/api/comandas/${numero}/cliente`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ cliente, vendaEsperada })
    });
    if (!resp.ok) throw new Error(await lerErro(resp, 'Não foi possível salvar o nome.'));
    if (selecionada === numero) nomeEditado = false;
    await carregarComandas();
    mostrarAlert('alert-comandas', cliente ? `Comanda ${numero}: nome "${cliente}" anotado.` : `Comanda ${numero} ficou sem nome.`, 'success');
  } catch (error) {
    mostrarAlert('alert-comandas', error.message, 'error');
  } finally {
    botao.disabled = false;
  }
}

// ── Nova comanda ─────────────────────────────────────────────────────────
// Com caixa aberto, vai direto para o PDV já na comanda nova (para bipar o pedido).
// Sem caixa aberto, a comanda abre vazia aqui; os itens entram pelo celular ou depois no caixa.

let caixaAbertoNovaComanda = null;

async function consultarCaixasAbertos() {
  const resp = await fetch('/api/caixas');
  if (!resp.ok) throw Error(await lerErro(resp, 'Não foi possível consultar os caixas.'));
  const dados = await resp.json();
  if (!Array.isArray(dados)) throw Error('Lista de caixas inválida.');
  return dados.filter(c => c.status === 'ABERTO' && Number.isSafeInteger(Number(c.numeroCaixa)) && Number(c.numeroCaixa) > 0)
    .sort((a,b)=>Number(a.numeroCaixa)-Number(b.numeroCaixa));
}
function opcoesCaixa(abertos) {
  return abertos.map(c => '<option value="' + Number(c.numeroCaixa) + '">Caixa ' + Number(c.numeroCaixa) + (c.nomeOperador ? ' · ' + escapeHtml(c.nomeOperador) : '') + '</option>').join('');
}
function atualizarDestinoNovaComanda() {
  caixaAbertoNovaComanda = Number(document.getElementById('nova-comanda-caixa').value) || null;
  document.getElementById('nova-comanda-explica').textContent = caixaAbertoNovaComanda
    ? 'Abre o PDV no Caixa ' + caixaAbertoNovaComanda + ' já com a comanda, para bipar o que o cliente pedir.'
    : 'A comanda fica aberta aqui, vazia. Os itens entram pelo celular do atendente ou quando abrirem um caixa.';
}

async function abrirNovaComanda() {
  limparAlert('alert-nova-comanda');
  const campo = document.getElementById('nova-comanda-numero');
  const ocupados = new Set(comandas.map(c => c.numero));
  let livre = 1;
  while (ocupados.has(livre) && livre < 9999) livre++;
  campo.value = String(livre);
  document.getElementById('nova-comanda-cliente').value = '';
  caixaAbertoNovaComanda = null;
  const destino = document.getElementById('nova-comanda-caixa');
  const wrap = document.getElementById('nova-comanda-caixa-wrap');
  destino.innerHTML = '<option value="">Somente abrir a comanda</option>';
  wrap.hidden = true;
  try {
    const abertos = await consultarCaixasAbertos();
    destino.innerHTML += opcoesCaixa(abertos);
    wrap.hidden = !abertos.length;
    destino.value = abertos.length ? String(abertos[0].numeroCaixa) : '';
    atualizarDestinoNovaComanda();
    if (!abertos.length) document.getElementById('nova-comanda-explica').textContent = 'Nenhum caixa aberto: a comanda fica aberta aqui, vazia. Os itens entram pelo celular do atendente ou quando abrirem um caixa.';
  } catch (e) {
    document.getElementById('nova-comanda-explica').textContent = 'Não foi possível consultar os caixas. Você pode abrir a comanda sem encaminhar ao PDV.';
  }
  document.getElementById('modal-nova-comanda').classList.add('open');
  campo.focus();
  campo.select();
}

function fecharNovaComanda() {
  document.getElementById('modal-nova-comanda').classList.remove('open');
}

async function criarComanda() {
  limparAlert('alert-nova-comanda');
  const numero = Number(document.getElementById('nova-comanda-numero').value);
  if (!Number.isInteger(numero) || numero < 1 || numero > 9999) {
    mostrarAlert('alert-nova-comanda', 'Digite o número do cartão, de 1 a 9999.', 'error');
    return;
  }
  if (comandas.some(c => c.numero === numero)) {
    mostrarAlert('alert-nova-comanda', `A comanda ${numero} já está aberta. Escolha outro número ou toque nela na lista.`, 'error');
    return;
  }
  const cliente = document.getElementById('nova-comanda-cliente').value.trim();
  const botao = document.getElementById('btn-criar-comanda');
  if (botao.disabled) return;
  botao.disabled = true;
  try {
    // Abre aqui mesmo (com o nome); com caixa aberto, o PDV retoma a comanda já aberta.
    const resp = await fetch(`/api/comandas/${numero}/abrir`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ cliente, vendaEsperada: 0 })
    });
    if (!resp.ok) throw new Error(await lerErro(resp, 'Não foi possível abrir a comanda.'));
    const criada = await resp.json();
    if (Number(criada.numero) !== numero || !Number.isSafeInteger(Number(criada.vendaId)) || Number(criada.vendaId) <= 0) {
      throw Error('A abertura não foi confirmada. Atualize a lista antes de tentar novamente.');
    }
    if (caixaAbertoNovaComanda) {
      window.location.href = `caixas.html?comanda=${numero}&venda=${criada.vendaId}&caixa=${caixaAbertoNovaComanda}`;
      return;
    }
    fecharNovaComanda();
    await carregarComandas();
    await selecionarComanda(numero, false, criada.vendaId);
    mostrarAlert('alert-comandas', `Comanda ${numero} aberta. Para lançar, use o celular do atendente ou abra um caixa.`, 'success');
  } catch (error) {
    mostrarAlert('alert-nova-comanda', error.message, 'error');
  } finally {
    botao.disabled = false;
  }
}

document.addEventListener('keydown', event => {
  if (event.key === 'Escape' && document.getElementById('modal-comandas-caixa')?.classList.contains('open')) { fecharEscolhaCaixa(); return; }
  if (!document.getElementById('modal-nova-comanda')?.classList.contains('open')) return;
  if (event.key === 'Enter' && event.target && ['nova-comanda-numero', 'nova-comanda-cliente'].includes(event.target.id)) { event.preventDefault(); criarComanda(); }
  if (event.key === 'Escape') fecharNovaComanda();
});

// O destino é sempre a venda observada; o operador escolhe o caixa quando há mais de um.
function selecaoConfirmada(numero, venda) {
  return numero === selecionada && detalheConfirmado === numero && venda === vendaSelecionada &&
    Number(detalheAtual?.vendaId) === venda;
}
function encaminharPDV(numero, venda, caixa) {
  if (!selecaoConfirmada(numero, venda) || !Number.isSafeInteger(caixa) || caixa <= 0) {
    mostrarAlert('alert-comandas', 'O atendimento mudou. Selecione novamente.', 'error');
    return;
  }
  window.location.href = 'caixas.html?comanda=' + numero + '&venda=' + venda + '&caixa=' + caixa;
}
async function cobrarComanda() {
  if (!selecionada || !selecaoConfirmada(selecionada, vendaSelecionada) || consultandoCaixas || cancelandoVenda !== null) return;
  const numero = selecionada, venda = vendaSelecionada;
  consultandoCaixas = true;
  mostrarDetalhe(detalheAtual);
  try {
    const abertos = await consultarCaixasAbertos();
    if (!selecaoConfirmada(numero, venda)) return;
    if (!abertos.length) {
      mostrarAlert('alert-comandas', 'Nenhum caixa aberto. Abra um caixa antes de continuar.', 'error');
      return;
    }
    if (abertos.length === 1) { encaminharPDV(numero, venda, Number(abertos[0].numeroCaixa)); return; }
    escolhaCaixa = {numero, venda, caixas:abertos.map(c=>Number(c.numeroCaixa))};
    document.getElementById('comandas-caixa-contexto').textContent = 'Comanda ' + numero + ' · ' + (detalheAtual.cliente || 'Sem nome') + ' · ' + moeda(detalheAtual.total);
    const select = document.getElementById('comandas-caixa-select');
    select.innerHTML = opcoesCaixa(abertos);
    document.getElementById('modal-comandas-caixa').classList.add('open');
    select.focus();
  } catch (e) { mostrarAlert('alert-comandas', e.message, 'error'); }
  finally {
    consultandoCaixas = false;
    if (document.getElementById('comandas-grade')) mostrarDetalhe(detalheAtual);
  }
}
function fecharEscolhaCaixa() {
  escolhaCaixa = null;
  document.getElementById('modal-comandas-caixa')?.classList.remove('open');
}
function confirmarEscolhaCaixa() {
  if (!escolhaCaixa) return;
  const {numero,venda,caixas} = escolhaCaixa;
  const caixa = Number(document.getElementById('comandas-caixa-select').value);
  if (!caixas.includes(caixa)) return;
  fecharEscolhaCaixa();
  encaminharPDV(numero,venda,caixa);
}
async function cancelarComandaVaziaCentral() {
  if (!selecionada || !selecaoConfirmada(selecionada, vendaSelecionada) || Number(detalheAtual.itens) !== 0 ||
      cancelandoVenda !== null || consultandoCaixas) return;
  const numero=selecionada, venda=vendaSelecionada;
  if (!window.confirm('Cancelar a comanda ' + numero + ' vazia e liberar o cartão?')) return;
  cancelandoVenda = venda;
  mostrarDetalhe(detalheAtual);
  try {
    const resp = await fetch('/api/comandas/' + numero + '?vendaEsperada=' + venda, {method:'DELETE'});
    if (!resp.ok) throw Error(await lerErro(resp, 'Não foi possível cancelar a comanda.'));
    if (selecaoConfirmada(numero,venda)) {
      selecionada=null; vendaSelecionada=null; detalheVersao++; nomeEditado=false; mostrarDetalhe(null);
    }
    await carregarComandas();
    mostrarAlert('alert-comandas', 'Comanda ' + numero + ' cancelada. Cartão liberado.', 'success');
  } catch (e) { mostrarAlert('alert-comandas', e.message, 'error'); }
  finally {
    cancelandoVenda=null;
    if (document.getElementById('comandas-grade')) mostrarDetalhe(detalheAtual);
  }
}

document.addEventListener('input', event => {
  if (!event.target) return;
  if (event.target.id === 'comandas-busca') { busca = event.target.value; pagina = 1; renderGrade(); }
  if (event.target.id === 'comandas-nome-input') nomeEditado = true;
});

function dataHistorico(valor) {
  if (!valor) return '—';
  const data = new Date(valor);
  return Number.isFinite(data.getTime()) ? data.toLocaleString('pt-BR', {dateStyle:'short',timeStyle:'short'}) : '—';
}
function linhaHistorico(c) {
  const estados = {FECHADA:'Encerrada',CANCELADA:'Cancelada',FINALIZADA:'Finalizada',PARCIALMENTE_CANCELADA:'Parcialmente estornada',RASCUNHO:'Rascunho'};
  const ru = v => v == null ? '—' : 'RU ' + v;
  return '<tr><td><strong>Comanda ' + escapeHtml(c.numero) + '</strong><br><small>Venda #' + escapeHtml(c.vendaId) + '</small></td>'
    + '<td>' + escapeHtml(c.cliente || 'Sem nome') + '</td>'
    + '<td>' + escapeHtml(estados[c.status] || c.status) + '<br><small>Venda: ' + escapeHtml(estados[c.statusVenda] || c.statusVenda) + '</small></td>'
    + '<td>' + escapeHtml(dataHistorico(c.abertaEm)) + '<br><small>' + escapeHtml(ru(c.abertaPor)) + '</small></td>'
    + '<td>' + escapeHtml(dataHistorico(c.fechadaEm)) + '<br><small>Pagamento: ' + escapeHtml(ru(c.finalizadaPor)) + ' · Cancelamento da venda: ' + escapeHtml(ru(c.canceladaPor)) + '</small></td>'
    + '<td>' + escapeHtml(c.valorTotal == null ? '—' : moeda(c.valorTotal)) + '</td></tr>';
}
async function carregarHistoricoComandas(pagina = 0, novoFiltro = true) {
  const secao = document.getElementById('comandas-historico');
  if (!secao || secao.hidden) return;
  const info = document.getElementById('comandas-hist-info');
  const area = document.getElementById('comandas-hist-resultados');
  const paginacao = document.getElementById('comandas-hist-paginacao');
  if (novoFiltro) {
    const form = document.getElementById('comandas-historico-form');
    if (!form.reportValidity()) return;
    historicoFiltro = Object.fromEntries(['inicio','fim','numero','status'].map(chave => [chave,document.getElementById('comandas-hist-' + chave).value]));
  }
  if (!historicoFiltro || pagina < 0) return;
  const versao = ++historicoVersao;
  const params = new URLSearchParams();
  for (const [chave,valor] of Object.entries(historicoFiltro)) if (valor) params.set(chave,valor);
  params.set('pagina',String(pagina));
  paginacao.hidden = true;
  area.replaceChildren();
  area.setAttribute('aria-busy','true');
  info.textContent = 'Consultando histórico…';
  try {
    const resp = await fetch('/api/comandas/historico?' + params);
    if (!resp.ok) throw Error(await lerErro(resp,'Não foi possível consultar o histórico.'));
    const dados = await resp.json();
    if (versao !== historicoVersao || !document.getElementById('comandas-historico')) return;
    if (!Array.isArray(dados.registros) || dados.pagina !== pagina) throw Error('Resposta de histórico inválida.');
    historicoPagina = pagina;
    document.getElementById('comandas-hist-inicio').value = dados.inicio;
    document.getElementById('comandas-hist-fim').value = dados.fim;
    historicoFiltro = {...historicoFiltro,inicio:dados.inicio,fim:dados.fim};
    info.textContent = dados.registros.length ? dados.registros.length + ' atendimentos nesta página.' : 'Nenhum atendimento encontrado nesta página.';
    area.innerHTML = dados.registros.length ? '<div class="comandas-history-scroll" tabindex="0" aria-label="Tabela de histórico"><table><thead><tr><th>Atendimento</th><th>Cliente</th><th>Situação</th><th>Abertura</th><th>Encerramento / operador</th><th>Total registrado</th></tr></thead><tbody>' + dados.registros.map(linhaHistorico).join('') + '</tbody></table></div>' : '';
    paginacao.hidden = pagina === 0 && !dados.temProxima;
    document.getElementById('comandas-hist-pagina').textContent = 'Página ' + (pagina+1);
    document.getElementById('comandas-hist-anterior').disabled = pagina === 0;
    document.getElementById('comandas-hist-proxima').disabled = !dados.temProxima;
  } catch (e) {
    if (versao !== historicoVersao) return;
    info.textContent = e.message || 'Histórico indisponível. Tente novamente.';
  } finally {
    if (versao === historicoVersao) area.setAttribute('aria-busy','false');
  }
}

document.addEventListener('submit', event => {
  if (event.target?.id === 'comandas-historico-form') { event.preventDefault(); carregarHistoricoComandas(); return; }
  if (event.target && event.target.id === 'comandas-nome-form') { event.preventDefault(); salvarNomeComanda(); }
});

function sincronizarControles() {
  document.querySelectorAll('[data-comandas-filter]').forEach(b => b.setAttribute('aria-pressed',String(b.dataset.comandasFilter === filtro)));
  document.querySelectorAll('[data-comandas-view]').forEach(b => b.setAttribute('aria-pressed',String(b.dataset.comandasView === modo)));
}
function resumoParaCopiar(d) {
  return [`Comanda ${d.numero}`, d.cliente ? `Cliente: ${d.cliente}` : 'Sem nome',
    ...(d.linhas || []).map(l => `${quantidade(l.quantidade)} × ${l.nome}${l.variacao && !VARIACOES_GENERICAS.has(l.variacao.toLowerCase()) ? ' ('+l.variacao+')' : ''} — ${moeda(l.subtotal)}`),
    `Total do consumo: ${moeda(d.total)}`, 'Conferência não fiscal — não comprova pagamento.'].join('\n');
}
document.addEventListener('change', event => {
  if (event.target.id === 'comandas-ordenacao') { ordem = event.target.value; pagina = 1; renderGrade(); }
  if (event.target.id === 'nova-comanda-caixa') atualizarDestinoNovaComanda();
});
document.addEventListener('click', async event => {
  const hist = event.target.closest?.('#comandas-hist-anterior,#comandas-hist-proxima');
  if (hist && !hist.disabled) { carregarHistoricoComandas(historicoPagina + (hist.id.endsWith('proxima') ? 1 : -1),false); return; }
  const controle = event.target.closest?.('[data-comandas-filter],[data-comandas-view],#comandas-limpar,#comandas-anterior,#comandas-proxima,#comandas-copiar,#comandas-imprimir');
  if (controle) {
    if (controle.dataset.comandasFilter) { filtro = controle.dataset.comandasFilter; pagina = 1; }
    else if (controle.dataset.comandasView) modo = controle.dataset.comandasView;
    else if (controle.id === 'comandas-limpar') {
      filtro = 'all'; busca = ''; ordem = 'numero'; pagina = 1;
      document.getElementById('comandas-busca').value = '';
      document.getElementById('comandas-ordenacao').value = 'numero';
    } else if (controle.id === 'comandas-anterior') pagina--;
    else if (controle.id === 'comandas-proxima') pagina++;
    else {
      if (!detalheAtual || detalheConfirmado !== selecionada) return;
      if (controle.id === 'comandas-imprimir') { window.print(); return; }
      try {
        await navigator.clipboard.writeText(resumoParaCopiar(detalheAtual));
        mostrarAlert('alert-comandas', 'Resumo da comanda copiado.', 'success');
      } catch {
        mostrarAlert('alert-comandas', 'Não foi possível copiar neste navegador. Use Imprimir conferência.', 'error');
      }
      return;
    }
    sincronizarControles(); renderGrade(); return;
  }
  const cartao = event.target.closest && event.target.closest('[data-comanda]');
  if (cartao && document.getElementById('comandas-grade')?.contains(cartao)) selecionarComanda(Number(cartao.dataset.comanda), true, Number(cartao.dataset.venda));
});

window.StockOSPages = window.StockOSPages || {};
window.StockOSPages.comandas = {
  mount: stockOSMount_comandas,
  deactivate() {
    if (atualizador) clearInterval(atualizador);
    atualizador=null; listaVersao++; detalheVersao++; historicoVersao++; fecharEscolhaCaixa();
  },
  activate() {
    Object.assign(window, { carregarComandas, cobrarComanda, selecionarComanda, abrirNovaComanda, fecharNovaComanda, criarComanda, cancelarComandaVaziaCentral, fecharEscolhaCaixa, confirmarEscolhaCaixa });
  }
};
if (/^\/comandas(?:\.html)?\/?$/.test(location.pathname)) {
  window.StockOSPages.comandas.activate();
}
document.addEventListener('DOMContentLoaded', stockOSMount_comandas);
})();
