/* Comandas abertas: o que cada mesa já consumiu, ao vivo, e o atalho para cobrar no caixa. */
(() => {
'use strict';

let comandas = [];
let selecionada = null;
let detalheConfirmado = null;
let detalheVersao = 0;
let atualizador = null;
let busca = '';
let nomeEditado = false; // quem está digitando o nome não perde o texto na atualização automática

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

function tempoAberta(abertaEm) {
  const minutos = Math.max(0, Math.round((Date.now() - new Date(abertaEm).getTime()) / 60000));
  if (minutos < 1) return 'agora há pouco';
  if (minutos < 60) return `há ${minutos} min`;
  return `há ${Math.floor(minutos / 60)} h ${String(minutos % 60).padStart(2, '0')} min`;
}

async function stockOSMount_comandas() {
  if (typeof paginaAtual === 'function' && paginaAtual() !== 'comandas') return;
  await carregarComandas();
  if (!atualizador) atualizador = setInterval(() => { if (!document.hidden) carregarComandas(); }, 10000);
}

async function carregarComandas() {
  try {
    const resp = await fetch('/api/comandas');
    if (!resp.ok) throw new Error(await lerErro(resp, 'Não foi possível carregar as comandas.'));
    comandas = (await resp.json()).sort((a, b) => a.numero - b.numero);
    limparAlert('alert-comandas');
    renderResumo();
    renderGrade();
    if (selecionada && !comandas.some(c => c.numero === selecionada)) {
      selecionada = null;
      mostrarDetalhe(null);
    } else if (selecionada) {
      await carregarDetalhe(selecionada);
    }
    document.getElementById('comandas-atualizado').textContent =
      'Atualizado às ' + new Date().toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  } catch (error) {
    mostrarAlert('alert-comandas', error.message, 'error');
  }
}

// Ícones estáticos: nenhum valor de cliente é interpolado em SVG.
const metricIcon = name => {
  const shapes = {
    ticket: '<rect x="3" y="6" width="18" height="12" rx="2"/><path d="M15 6v3m0 3v1m0 3v2"/>',
    wallet: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M21 10h-6a2 2 0 0 0 0 4h6"/>',
    box: '<path d="m12 3 9 5-9 5-9-5 9-5zM3 8v8l9 5 9-5V8M12 13v8"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>'
  };
  return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">' + (shapes[name] || '') + '</svg>';
};
function renderResumo() {
  const total = comandas.reduce((soma, c) => soma + Number(c.total || 0), 0);
  const itens = comandas.reduce((soma, c) => soma + Number(c.itens || 0), 0);
  const maisAntiga = comandas.reduce((antiga, c) => (!antiga || new Date(c.abertaEm) < new Date(antiga.abertaEm) ? c : antiga), null);
  document.getElementById('comandas-resumo').innerHTML = [
    { icon: 'ticket', label: 'Abertas', value: comandas.length, sub: comandas.length === 1 ? 'mesa consumindo agora' : 'mesas consumindo agora' },
    { icon: 'wallet', label: 'Em aberto', value: moeda(total), sub: 'a receber quando pagarem' },
    { icon: 'box', label: 'Itens lançados', value: quantidade(itens), sub: 'em todas as comandas abertas' },
    { icon: 'clock', label: 'Mais antiga', value: maisAntiga ? `Comanda ${maisAntiga.numero}` : '—', sub: maisAntiga ? (maisAntiga.cliente ? maisAntiga.cliente + ' · ' : '') + 'aberta ' + tempoAberta(maisAntiga.abertaEm) : 'nenhuma aberta' }
  ].map((card, index) => `
    <div class="page-summary-card comandas-metric" data-metric="${index}">
      <div class="comandas-metric-head"><div class="page-summary-label">${card.label}</div><span class="comandas-metric-icon" aria-hidden="true">${metricIcon(card.icon)}</span></div>
      <div class="page-summary-value">${escapeHtml(String(card.value))}</div>
      <div class="page-summary-sub">${escapeHtml(card.sub)}</div>
    </div>`).join('');
}

function renderGrade() {
  const contagem = document.getElementById('comandas-contagem');
  const grade = document.getElementById('comandas-grade');
  const focoAnterior = grade.contains(document.activeElement) ? document.activeElement.dataset.comanda : null;
  contagem.textContent = `${comandas.length} aberta${comandas.length === 1 ? '' : 's'}`;
  if (!comandas.length) {
    grade.innerHTML = '<div class="empty">Nenhuma comanda aberta. Para abrir uma, use "+ Nova comanda", bipe o cartão no caixa ou digite o número no celular do atendente.</div>';
    return;
  }
  const termo = semAcento(busca.trim());
  const visiveis = !termo ? comandas : comandas.filter(c => /^\d+$/.test(termo)
    ? String(c.numero).startsWith(termo)
    : semAcento(c.cliente).includes(termo));
  if (termo && document.querySelector('.app.stockos-shell-v2')) contagem.textContent = `${visiveis.length} de ${comandas.length}`;
  if (!visiveis.length) {
    grade.innerHTML = `<div class="empty">Nenhuma comanda aberta com "${escapeHtml(busca.trim())}".</div>`;
    return;
  }
  grade.innerHTML = visiveis.map(c => `
    <button type="button" class="comanda-cartao${c.numero === selecionada ? ' comanda-cartao--ativa' : ''}" data-comanda="${c.numero}" aria-pressed="${c.numero === selecionada}">
      <span class="comanda-cartao__top"><span class="comanda-cartao__numero">Comanda ${c.numero}</span><span class="comanda-cartao__status">Aberta</span></span>
      <span class="comanda-cartao__cliente">${c.cliente ? escapeHtml(c.cliente) : 'Sem nome'}</span>
      <span class="comanda-cartao__balance"><span>Consumo</span><strong class="comanda-cartao__total">${moeda(c.total)}</strong></span>
      <span class="comanda-cartao__info"><span>${quantidade(c.itens)} ${Number(c.itens) === 1 ? 'item' : 'itens'}</span><span>${tempoAberta(c.abertaEm)}</span><span class="comanda-cartao__arrow" aria-hidden="true">→</span></span>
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
    if (numero === selecionada && versao === detalheVersao) mostrarDetalhe(detalhe);
  } catch (error) {
    if (numero !== selecionada || versao !== detalheVersao) return;
    mostrarDetalhe(null);
    mostrarAlert('alert-comandas', 'Não foi possível carregar esta comanda.', 'error');
  }
}

function mostrarDetalhe(detalhe) {
  detalheConfirmado = detalhe ? Number(detalhe.numero) : null;
  document.getElementById('btn-cobrar-comanda').disabled = !detalhe || detalheConfirmado !== selecionada;
  document.getElementById('comandas-detalhe-vazio').hidden = !!detalhe;
  document.getElementById('comandas-detalhe-conteudo').hidden = !detalhe;
  if (!detalhe) return;
  document.getElementById('comandas-detalhe-titulo').textContent = `Comanda ${detalhe.numero}`;
  document.getElementById('comandas-detalhe-cliente').textContent = detalhe.cliente || '';
  const campoNome = document.getElementById('comandas-nome-input');
  if (!nomeEditado && document.activeElement !== campoNome) campoNome.value = detalhe.cliente || '';
  document.getElementById('comandas-detalhe-total').textContent = moeda(detalhe.total);
  const hora = new Date(detalhe.abertaEm).toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' });
  document.getElementById('comandas-detalhe-info').textContent = `Aberta às ${hora} (${tempoAberta(detalhe.abertaEm)}) · ${quantidade(detalhe.itens)} itens`;
  document.getElementById('comandas-detalhe-linhas').innerHTML = (detalhe.linhas || []).length
    ? detalhe.linhas.map(l => `<li><span>${quantidade(l.quantidade)} × ${escapeHtml(l.nome)}${l.variacao && !VARIACOES_GENERICAS.has(l.variacao.toLowerCase()) ? ` <small>${escapeHtml(l.variacao)}</small>` : ''}</span><span>${moeda(l.subtotal)}</span></li>`).join('')
    : '<li class="inline-note">Nada lançado ainda.</li>';
}

async function selecionarComanda(numero, mostrarNoMobile = false) {
  if (numero !== selecionada) {
    nomeEditado = false;
    mostrarDetalhe(null);
  }
  selecionada = numero;
  renderGrade();
  await carregarDetalhe(numero);
  if (mostrarNoMobile && numero === selecionada && document.querySelector('.app.stockos-shell-v2') && window.innerWidth <= 1150 && !document.getElementById('comandas-detalhe-conteudo').hidden) {
    const painel = document.getElementById('comandas-detalhe');
    painel.scrollIntoView({ block: 'start', behavior: 'instant' });
    painel.focus({ preventScroll: true });
  }
}

async function salvarNomeComanda() {
  if (!selecionada) return;
  const numero = selecionada;
  const cliente = document.getElementById('comandas-nome-input').value.trim();
  const botao = document.getElementById('btn-salvar-nome');
  botao.disabled = true;
  try {
    const resp = await fetch(`/api/comandas/${numero}/cliente`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ cliente })
    });
    if (!resp.ok) throw new Error(await lerErro(resp, 'Não foi possível salvar o nome.'));
    nomeEditado = false;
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

async function abrirNovaComanda() {
  limparAlert('alert-nova-comanda');
  const campo = document.getElementById('nova-comanda-numero');
  const ocupados = new Set(comandas.map(c => c.numero));
  let livre = 1;
  while (ocupados.has(livre) && livre < 9999) livre++;
  campo.value = String(livre);
  document.getElementById('nova-comanda-cliente').value = '';
  caixaAbertoNovaComanda = null;
  try {
    const resp = await fetch('/api/caixas');
    if (resp.ok) {
      const abertos = (await resp.json()).filter(c => c.status === 'ABERTO').sort((a, b) => a.numeroCaixa - b.numeroCaixa);
      caixaAbertoNovaComanda = abertos.length ? abertos[0].numeroCaixa : null;
    }
  } catch (e) {
    caixaAbertoNovaComanda = null;
  }
  document.getElementById('nova-comanda-explica').textContent = caixaAbertoNovaComanda
    ? `Abre o PDV no Caixa ${caixaAbertoNovaComanda} já com a comanda, para bipar o que o cliente pedir.`
    : 'Nenhum caixa aberto: a comanda fica aberta aqui, vazia. Os itens entram pelo celular do atendente ou quando abrirem um caixa.';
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
  botao.disabled = true;
  try {
    // Abre aqui mesmo (com o nome); com caixa aberto, o PDV retoma a comanda já aberta.
    const resp = await fetch(`/api/comandas/${numero}/abrir`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ cliente })
    });
    if (!resp.ok) throw new Error(await lerErro(resp, 'Não foi possível abrir a comanda.'));
    if (caixaAbertoNovaComanda) {
      window.location.href = `caixas.html?comanda=${numero}`;
      return;
    }
    fecharNovaComanda();
    await carregarComandas();
    await selecionarComanda(numero);
    mostrarAlert('alert-comandas', `Comanda ${numero} aberta. Para lançar, use o celular do atendente ou abra um caixa.`, 'success');
  } catch (error) {
    mostrarAlert('alert-nova-comanda', error.message, 'error');
  } finally {
    botao.disabled = false;
  }
}

document.addEventListener('keydown', event => {
  if (!document.getElementById('modal-nova-comanda')?.classList.contains('open')) return;
  if (event.key === 'Enter' && event.target && ['nova-comanda-numero', 'nova-comanda-cliente'].includes(event.target.id)) { event.preventDefault(); criarComanda(); }
  if (event.key === 'Escape') fecharNovaComanda();
});

// Encaminha a comanda selecionada ao fluxo de cobrança do caixa.
function cobrarComanda() {
  if (!selecionada || detalheConfirmado !== selecionada) return;
  window.location.href = `caixas.html?comanda=${selecionada}`;
}

document.addEventListener('input', event => {
  if (!event.target) return;
  if (event.target.id === 'comandas-busca') { busca = event.target.value; renderGrade(); }
  if (event.target.id === 'comandas-nome-input') nomeEditado = true;
});

document.addEventListener('submit', event => {
  if (event.target && event.target.id === 'comandas-nome-form') { event.preventDefault(); salvarNomeComanda(); }
});

document.addEventListener('click', event => {
  const cartao = event.target.closest && event.target.closest('[data-comanda]');
  if (cartao && document.getElementById('comandas-grade')?.contains(cartao)) selecionarComanda(Number(cartao.dataset.comanda), true);
});

window.StockOSPages = window.StockOSPages || {};
window.StockOSPages.comandas = {
  mount: stockOSMount_comandas,
  activate() {
    Object.assign(window, { carregarComandas, cobrarComanda, selecionarComanda, abrirNovaComanda, fecharNovaComanda, criarComanda });
  }
};
if (/^\/comandas(?:\.html)?\/?$/.test(location.pathname)) {
  window.StockOSPages.comandas.activate();
}
document.addEventListener('DOMContentLoaded', stockOSMount_comandas);
})();
