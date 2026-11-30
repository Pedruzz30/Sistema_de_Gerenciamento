/*
 * Celular do atendente: entra com nome e PIN, abre a comanda pelo número ou pelo cartão,
 * monta o pedido e lança de uma vez. Tirar item e receber ficam no caixa.
 */
(() => {
'use strict';

const $ = id => document.getElementById(id);
let operadorEscolhido = null;
let atendente = null;
let cardapio = [];
let teclas = [];
let comanda = null;
let pedido = [];
let leitor = null;
let avisoTimer = null;
let tentativaPedido = null;
let enviandoPedido = false;
let versaoSessao = 0;
let saindo = false;

function sessaoAtual(versao) {
  if (versao !== versaoSessao) {
    const erro = new Error('Sessão anterior encerrada.');
    erro.status = 401;
    throw erro;
  }
}

function trocarSessao(novo) {
  versaoSessao++;
  atendente = novo;
  comanda = null;
  pedido = [];
  tentativaPedido = null;
  enviandoPedido = false;
  cardapio = [];
  teclas = [];
  fecharCamera();
  $('cliente-comanda').value = '';
  $('busca').value = '';
  $('comanda-linhas').innerHTML = '';
  $('comandas-lista').innerHTML = '';
  renderPedido();
  aviso('');
}

const moeda = valor => Number(valor || 0).toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
const escapeHtml = texto => String(texto ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const semAcento = texto => String(texto || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();
const qtdTexto = q => String(Number(q)).replace('.', ',');

async function api(caminho, opcoes) {
  const versao = versaoSessao;
  let resp;
  try {
    resp = await fetch(caminho, Object.assign({ headers: { 'Content-Type': 'application/json' }, credentials: 'same-origin' }, opcoes || {}));
  } catch (erro) { sessaoAtual(versao); throw erro; }
  sessaoAtual(versao);
  if (resp.status === 401) {
    if (caminho !== '/api/auth/celular/entrar' && caminho !== '/api/auth/celular/operadores') {
      trocarSessao(null);
      mostrarTela('entrar');
      carregarOperadores();
    }
    const erro = new Error('Entre de novo com o seu PIN.');
    erro.status = 401;
    throw erro;
  }
  if (!resp.ok) {
    let corpo = {};
    try { corpo = await resp.json(); } catch (e) { corpo = {}; }
    sessaoAtual(versao);
    const erro = new Error(corpo.erro || corpo.mensagem || 'Não deu certo. Tente de novo.');
    erro.status = resp.status;
    erro.codigo = corpo.codigo;
    throw erro;
  }
  let resultado;
  try { resultado = resp.status === 204 ? null : await resp.json(); }
  catch (erro) { sessaoAtual(versao); throw erro; }
  sessaoAtual(versao);
  return resultado;
}

function aviso(texto, tipo) {
  const el = $('aviso');
  clearTimeout(avisoTimer);
  el.textContent = texto || '';
  el.className = 'aviso aviso--' + (tipo || 'info');
  el.hidden = !texto;
  if (texto && tipo === 'ok') avisoTimer = setTimeout(() => { el.hidden = true; }, 5000);
}

function mostrarTela(nome) {
  ['entrar', 'comandas', 'comanda', 'saindo'].forEach(tela => { $('tela-' + tela).hidden = tela !== nome; });
  $('quem-box').hidden = !atendente;
  window.scrollTo(0, 0);
}

// ── Entrar ──────────────────────────────────────────────────────────────

async function carregarOperadores() {
  const versao = versaoSessao;
  try {
    const lista = await api('/api/auth/celular/operadores');
    $('operadores').innerHTML = lista.length
      ? lista.map(o => `<button type="button" class="operador" data-ru="${o.ru}">${escapeHtml(o.nome)}</button>`).join('')
      : '<p class="nota">Ninguém tem PIN ainda. No notebook, cada atendente cria o seu PIN ao entrar.</p>';
  } catch (erro) {
    if (versao !== versaoSessao) return;
    $('operadores').innerHTML = `<p class="nota">${escapeHtml(erro.message)}</p>`;
  }
  $('pin-form').hidden = true;
  operadorEscolhido = null;
}

function escolherOperador(botao) {
  document.querySelectorAll('.operador').forEach(b => b.classList.toggle('operador--escolhido', b === botao));
  operadorEscolhido = Number(botao.dataset.ru);
  $('pin-nome').textContent = botao.textContent;
  $('pin').value = '';
  $('pin-form').hidden = false;
  $('pin').focus();
}

async function entrar(event) {
  event.preventDefault();
  const pin = $('pin').value.trim();
  if (saindo || $('btn-entrar').disabled || atendente) return;
  if (!operadorEscolhido || !/^\d{4,6}$/.test(pin)) {
    aviso('Digite o seu PIN (4 a 6 números).', 'erro');
    return;
  }
  $('btn-entrar').disabled = true;
  let versao = ++versaoSessao;
  try {
    const usuario = await api('/api/auth/celular/entrar', { method: 'POST', body: JSON.stringify({ ru: operadorEscolhido, pin }) });
    trocarSessao({ ru: usuario.ru, nome: `${usuario.nome} ${usuario.sobrenome || ''}`.trim() });
    versao = versaoSessao;
    aviso('');
    await iniciar();
  } catch (erro) {
    if (versao === versaoSessao) {
      trocarSessao(null);
      mostrarTela('entrar');
      $('pin').value = '';
      aviso(erro.message, 'erro');
      $('pin').focus();
    }
  } finally {
    $('btn-entrar').disabled = false;
  }
}

async function iniciar() {
  const versao = versaoSessao;
  $('quem').textContent = atendente.nome;
  const [opcoes, rapidas] = await Promise.all([api('/api/pdv/teclas/opcoes'), api('/api/pdv/teclas')]);
  sessaoAtual(versao);
  cardapio = opcoes;
  teclas = rapidas;
  mostrarTela('comandas');
  await carregarComandas();
  sessaoAtual(versao);
  restaurarPedidoPendente();
}

async function sair() {
  if (enviandoPedido || saindo) return;
  if (tentativaPedido && !confirm('Existe um pedido sem confirmação. Ele ficará guardado para este operador. Sair mesmo assim?')) return;
  if (!tentativaPedido && pedido.length && !confirm('O pedido ainda não foi lançado. Sair mesmo assim?')) return;
  saindo = true;
  trocarSessao(null);
  // Hide operational data immediately, but do not show a new login as if
  // the old server session had been revoked before receiving confirmation.
  mostrarTela('saindo');
  $('btn-repetir-saida').hidden = true;
  aviso('Encerrando a sessão…', 'info');
  try {
    const resp = await fetch('/api/auth/logout', { method: 'POST', credentials: 'same-origin' });
    if (!resp.ok && resp.status !== 401) throw new Error('Logout não confirmado');
    mostrarTela('entrar');
    aviso('');
    void carregarOperadores();
  } catch (e) {
    aviso('Não foi possível confirmar a saída no servidor. Confira a conexão e tente novamente.', 'erro');
    $('btn-repetir-saida').hidden = false;
  } finally { saindo = false; }
}

// ── Comandas ────────────────────────────────────────────────────────────

async function carregarComandas() {
  try {
    const lista = (await api('/api/comandas')).sort((a, b) => a.numero - b.numero);
    const agora = Date.now();
    $('comandas-lista').innerHTML = lista.length ? lista.map(c => {
      const minutos = Math.max(0, Math.round((agora - new Date(c.abertaEm).getTime()) / 60000));
      const tempo = minutos < 60 ? `${minutos} min` : `${Math.floor(minutos / 60)} h ${minutos % 60} min`;
      return `<button type="button" class="comanda-card" data-numero="${c.numero}" data-venda="${c.vendaId}">
        <span>Comanda ${c.numero}</span>${c.cliente ? `<em>${escapeHtml(c.cliente)}</em>` : ''}<strong>${moeda(c.total)}</strong><small>${qtdTexto(c.itens)} itens · há ${tempo}</small></button>`;
    }).join('') : '<p class="nota">Nenhuma comanda aberta.</p>';
  } catch (erro) {
    if (erro.status !== 401) aviso(erro.message, 'erro');
  }
}

function numeroDigitado(texto) {
  const limpo = String(texto || '').trim();
  if (/^\d{1,4}$/.test(limpo) && Number(limpo) >= 1) return Number(limpo);
  return numeroDoCartao(limpo);
}

/** Cartão da comanda: EAN-13 que começa com 29, número nos 10 dígitos seguintes. */
function numeroDoCartao(codigo) {
  if (!/^29\d{11}$/.test(codigo)) return null;
  let soma = 0;
  for (let i = 0; i < 12; i++) soma += Number(codigo[i]) * (i % 2 === 0 ? 1 : 3);
  if ((10 - (soma % 10)) % 10 !== Number(codigo[12])) return null;
  const numero = Number(codigo.slice(2, 12));
  return numero >= 1 && numero <= 9999 ? numero : null;
}

// Abre ou consulta a comanda identificada pelo número informado.
async function abrirComanda(numero, vendaEsperada = null) {
  if (!atendente || saindo) return;
  if (tentativaPedido || enviandoPedido) { aviso('Confira o pedido pendente antes de abrir outra comanda.', 'erro'); return; }
  if (!numero) {
    aviso('Digite o número da comanda, de 1 a 9999.', 'erro');
    return;
  }
  try {
    const atual = await api(`/api/comandas/${numero}`);
    if (vendaEsperada != null && Number(atual.vendaId) !== Number(vendaEsperada)) {
      aviso('O cartão foi reutilizado. Atualize a lista e selecione novamente.', 'erro');
      await carregarComandas();
      return;
    }
    comanda = atual;
  } catch (erro) {
    if (vendaEsperada != null && erro.codigo === 'COMANDA_NAO_ENCONTRADA') {
      aviso('Este atendimento foi encerrado. Selecione novamente.', 'erro');
      await carregarComandas();
      return;
    }
    if (erro.codigo !== 'COMANDA_NAO_ENCONTRADA') {
      if (erro.status !== 401) aviso(erro.message, 'erro');
      return;
    }
    // Ainda não existe: abre de verdade quando o primeiro pedido for lançado.
    comanda = { numero, total: 0, itens: 0, linhas: [], nova: true };
  }
  pedido = [];
  $('numero-comanda').value = '';
  $('busca').value = '';
  $('cliente-comanda').value = comanda.cliente || '';
  aviso(comanda.nova ? `Comanda ${numero} nova: monte o pedido e lance.` : '', 'info');
  mostrarTela('comanda');
  renderComanda();
}

function voltarComandas() {
  if (tentativaPedido || enviandoPedido) { aviso('Confira o pedido pendente antes de voltar.', 'erro'); return; }
  if (pedido.length && !confirm('O pedido ainda não foi lançado. Voltar mesmo assim?')) return;
  pedido = [];
  comanda = null;
  aviso('');
  mostrarTela('comandas');
  carregarComandas();
}

// ── Uma comanda ─────────────────────────────────────────────────────────

function renderComanda() {
  $('comanda-titulo').textContent = `Comanda ${comanda.numero}`;
  if (document.activeElement !== $('cliente-comanda')) $('cliente-comanda').value = comanda.cliente || '';
  $('comanda-total').textContent = moeda(comanda.total);
  const linhas = comanda.linhas || [];
  $('lancados-resumo').textContent = linhas.length ? `Já lançado: ${qtdTexto(comanda.itens)} itens` : 'Nada lançado ainda';
  $('comanda-linhas').innerHTML = linhas.map(l => `<li><span>${qtdTexto(l.quantidade)} × ${escapeHtml(l.nome)}${l.variacao ? ' <small>' + escapeHtml(l.variacao) + '</small>' : ''}</span><span>${moeda(l.subtotal)}</span></li>`).join('');
  $('teclas').innerHTML = teclas.map(t => `<button type="button" class="tecla" data-variacao="${t.variacaoId}">+ ${escapeHtml(t.itemNome)}</button>`).join('');
  renderResultados();
  renderPedido();
}

function nomeDe(v) {
  return v.variacaoNome ? `${v.itemNome} · ${v.variacaoNome}` : v.itemNome;
}

function renderResultados() {
  const busca = semAcento($('busca').value.trim());
  if (!busca) { $('resultados').innerHTML = ''; return; }
  const achados = cardapio.filter(v => semAcento(v.itemNome + ' ' + v.variacaoNome).includes(busca)).slice(0, 20);
  $('resultados').innerHTML = achados.length
    ? achados.map(v => `<button type="button" class="produto" data-variacao="${v.variacaoId}"><span>${escapeHtml(v.itemNome)} <small>${escapeHtml(v.variacaoNome)}</small></span><strong>${moeda(v.precoVenda)}</strong></button>`).join('')
    : '<p class="nota">Nada com esse nome.</p>';
}

function adicionar(variacaoId) {
  if (tentativaPedido || enviandoPedido) return;
  const variacao = cardapio.find(v => Number(v.variacaoId) === Number(variacaoId))
    || teclas.find(v => Number(v.variacaoId) === Number(variacaoId));
  if (!variacao) return;
  const existente = pedido.find(p => p.variacaoId === Number(variacaoId));
  if (existente) existente.quantidade += 1;
  else pedido.push({ variacaoId: Number(variacaoId), nome: variacao.itemNome, variacao: variacao.variacaoNome, preco: Number(variacao.precoVenda), quantidade: 1 });
  if (navigator.vibrate) navigator.vibrate(15);
  renderPedido();
}

function mudarQuantidade(variacaoId, delta) {
  if (tentativaPedido || enviandoPedido) return;
  const item = pedido.find(p => p.variacaoId === Number(variacaoId));
  if (!item) return;
  item.quantidade += delta;
  if (item.quantidade <= 0) pedido = pedido.filter(p => p !== item);
  renderPedido();
}

function renderPedido() {
  $('pedido').innerHTML = pedido.length ? pedido.map(p => `
    <li><span class="nome">${escapeHtml(p.nome)}<small>${escapeHtml(p.variacao)} · ${moeda(p.preco * p.quantidade)}</small></span>
      <span class="qtd"><button type="button" data-menos="${p.variacaoId}" aria-label="Menos ${escapeHtml(p.nome)}">−</button><span>${p.quantidade}</span><button type="button" data-mais="${p.variacaoId}" aria-label="Mais ${escapeHtml(p.nome)}">+</button></span></li>`).join('')
    : '<li class="pedido-vazio">Toque nos produtos para montar o pedido.</li>';
  const quantos = pedido.reduce((s, p) => s + p.quantidade, 0);
  const valor = pedido.reduce((s, p) => s + p.preco * p.quantidade, 0);
  const bloqueado = !!tentativaPedido || enviandoPedido;
  for (const id of ['cliente-comanda','busca','btn-voltar']) $(id).disabled = bloqueado;
  for (const id of ['teclas','resultados','pedido']) $(id).inert = bloqueado;
  $('btn-lancar').disabled = enviandoPedido || (!tentativaPedido && quantos === 0);
  $('btn-lancar').textContent = enviandoPedido ? 'Confirmando…' : tentativaPedido ? 'Conferir pedido pendente' :
    quantos ? `Lançar ${quantos} ${quantos === 1 ? 'item' : 'itens'} · ${moeda(valor)}` : 'Lançar na comanda';
  $('pedido-pendente').hidden = !tentativaPedido;
}

// Persiste somente a referência: nenhum produto, nome de cliente ou PIN.
function chavePedidoPendente() { return 'stockos.mobile.pedido.v2.' + atendente.ru + '.'; }
function validarReferenciaPedido(t) {
  if(!t||Number(t.ru)!==Number(atendente.ru)||!Number.isSafeInteger(t.numero)||t.numero<1||t.numero>9999
      ||typeof t.chave!=='string'||!t.chave||t.chave.length>120
      ||!Number.isSafeInteger(t.vendaEsperada)||t.vendaEsperada<0
      ||!Number.isSafeInteger(t.quantos)||t.quantos<=0)throw Error('Registro local de pedido inválido.');
  return t;
}
function lerPedidoPendente() {
  const storage=window.localStorage, prefixo=chavePedidoPendente();
  // Migra o formato anterior, descartando o corpo que continha o nome e os itens.
  const antiga='stockos.mobile.pedido.v1.'+atendente.ru;
  const legado=storage.getItem(antiga);
  if(legado){
    const v=JSON.parse(legado);
    const t=validarReferenciaPedido({ru:v.ru,numero:v.numero,chave:v.chave,quantos:v.quantos,
      vendaEsperada:JSON.parse(v.corpo).vendaEsperada});
    if(!storage.getItem(prefixo+t.chave))storage.setItem(prefixo+t.chave,JSON.stringify(t));
    storage.removeItem(antiga);
  }
  const chaves=[];
  for(let i=0;i<storage.length;i++){const k=storage.key(i);if(k?.startsWith(prefixo))chaves.push(k);}
  for(const k of chaves.sort()){
    const raw=storage.getItem(k);
    if(!raw)continue;
    const t=validarReferenciaPedido(JSON.parse(raw));
    if(k!==prefixo+t.chave)throw Error('Identidade da tentativa inválida.');
    return t;
  }
  return null;
}
function limparPedidoPendente(t) {
  window.localStorage.removeItem(chavePedidoPendente()+t.chave);
}
function restaurarPedidoPendente() {
  try {
    const t=lerPedidoPendente();
    if(!t)return false;
    tentativaPedido=t;
    comanda={numero:t.numero,vendaId:t.vendaEsperada,total:0,itens:0,linhas:[]};
    pedido=[];
    mostrarTela('comanda');
    renderComanda();
    aviso('Pedido anterior sem confirmação. Confira no servidor; se não tiver sido registrado, a tentativa será bloqueada.', 'erro');
    return true;
  } catch (erro) {
    aviso('Não foi possível recuperar o pedido local. Confira a conta com o caixa antes de lançar novamente.', 'erro');
    return false;
  }
}
async function mostrarResultadoPedido(t,recibo,cancelada) {
  const versao=versaoSessao;
  let atual=null;
  try { atual=await api('/api/comandas/'+t.numero); }
  catch(erro){if(erro.codigo!=='COMANDA_NAO_ENCONTRADA')throw erro;}
  sessaoAtual(versao);
  limparPedidoPendente(t);
  tentativaPedido=null;
  pedido=[];
  $('busca').value='';
  if(atual && Number(atual.vendaId)===Number(recibo.vendaId) && Number(recibo.vendaId)>0){
    comanda=atual;
    renderComanda();
  }else{
    comanda=null;
    mostrarTela('comandas');
    await carregarComandas();
    sessaoAtual(versao);
  }
  if(cancelada)aviso('Tentativa anterior bloqueada. Nenhum item foi lançado por ela. Confira a comanda e monte o pedido novamente, se necessário.','info');
  else if(comanda)aviso(`${t.quantos} ${t.quantos===1?'item lançado':'itens lançados'} na comanda ${t.numero}.`,'ok');
  else aviso('Pedido anterior confirmado. O cartão original já foi encerrado ou reutilizado.','ok');
  restaurarPedidoPendente();
}
async function lancar() {
  if (enviandoPedido || !atendente || (!tentativaPedido && (!pedido.length || !comanda))) return;
  const versao=versaoSessao;
  enviandoPedido=true;
  renderPedido();
  const recuperacao=!!tentativaPedido;
  let respostaRecebida=false;
  try {
    if (recuperacao) {
      const t=tentativaPedido;
      const r=await api('/api/comandas/'+t.numero+'/recuperar-lancamento',{
        method:'POST',headers:{'Content-Type':'application/json','Idempotency-Key':t.chave},
        body:JSON.stringify({vendaEsperada:t.vendaEsperada})
      });
      if(Number(r?.numero)!==t.numero||typeof r.executada!=='boolean'||typeof r.cancelada!=='boolean'
          ||r.executada===r.cancelada||!Number.isSafeInteger(r.vendaId)
          ||(r.executada?(r.vendaId<=0||(t.vendaEsperada>0&&r.vendaId!==t.vendaEsperada)):r.vendaId!==t.vendaEsperada))throw Error('Recibo de recuperação inválido.');
      await mostrarResultadoPedido(t,r,r.cancelada);
      return;
    }
    // O corpo só permanece em memória durante o primeiro envio.
    const corpo=JSON.stringify({itens:pedido.map(p=>({variacaoId:p.variacaoId,quantidade:p.quantidade})),
      cliente:$('cliente-comanda').value.trim(),vendaEsperada:comanda.nova?0:comanda.vendaId});
    const reservar=()=>{
      sessaoAtual(versao);
      if(lerPedidoPendente())return null;
      const chave='mobile-'+(window.crypto?.randomUUID?.() || Array.from(window.crypto.getRandomValues(new Uint8Array(16)), b=>b.toString(16).padStart(2,'0')).join(''));
      const t=validarReferenciaPedido({ru:atendente.ru,numero:comanda.numero,chave,
        vendaEsperada:comanda.nova?0:comanda.vendaId,quantos:pedido.reduce((s,p)=>s+p.quantidade,0)});
      window.localStorage.setItem(chavePedidoPendente()+t.chave,JSON.stringify(t));
      return t;
    };
    const reservada=window.navigator?.locks?.request
      ?await window.navigator.locks.request(chavePedidoPendente(),reservar):reservar();
    sessaoAtual(versao);
    tentativaPedido=reservada;
    if(!tentativaPedido){restaurarPedidoPendente();return;}
    const t=tentativaPedido;
    const recibo=await api('/api/comandas/'+t.numero+'/lancar',{
      method:'POST',headers:{'Content-Type':'application/json','Idempotency-Key':t.chave},body:corpo
    });
    respostaRecebida=true;
    if(Number(recibo?.numero)!==t.numero||!Number.isSafeInteger(recibo?.vendaId)||recibo.vendaId<=0
        ||(t.vendaEsperada>0&&recibo.vendaId!==t.vendaEsperada))throw Error('Recibo de pedido inválido.');
    await mostrarResultadoPedido(t,recibo,false);
  } catch(erro) {
    if(versao!==versaoSessao)return;
    if(tentativaPedido && !recuperacao && !respostaRecebida && erro.status>=400 && erro.status<500 && ![401,408,409,425,429].includes(erro.status)){
      limparPedidoPendente(tentativaPedido);
      tentativaPedido=null;
    }
    if(erro.status!==401)aviso(tentativaPedido
      ?'Resultado não confirmado. Confira o pedido pendente sem lançar novamente os produtos. '+erro.message
      :erro.message,'erro');
  } finally {
    if(versao===versaoSessao){
      enviandoPedido=false;
      renderPedido();
    }
  }
}

// ── Câmera: ler o cartão ────────────────────────────────────────────────

function carregarLeitor() {
  if (window.ZXing) return Promise.resolve();
  return new Promise((resolve, reject) => {
    const script = document.createElement('script');
    script.src = '/vendor/zxing-0.21.3.min.js';
    script.onload = resolve;
    script.onerror = () => reject(new Error('Não foi possível carregar o leitor.'));
    document.head.appendChild(script);
  });
}

// Aciona o leitor para identificar a comanda pelo cartão.
async function lerCartao() {
  if (!atendente || saindo) return;
  const versao=versaoSessao;
  if (!window.isSecureContext || !navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    aviso('A câmera precisa da conexão segura (veja "Primeira vez neste celular?"). Digite o número.', 'erro');
    return;
  }
  try {
    await carregarLeitor();
    sessaoAtual(versao);
    const dicas = new Map([[ZXing.DecodeHintType.POSSIBLE_FORMATS, [ZXing.BarcodeFormat.EAN_13]]]);
    leitor = new ZXing.BrowserMultiFormatReader(dicas);
    $('camera').hidden = false;
    await leitor.decodeFromConstraints({ video: { facingMode: 'environment' } }, 'camera-video', resultado => {
      if (!resultado || versao!==versaoSessao) return;
      const numero = numeroDoCartao(resultado.getText());
      if (!numero) return;
      fecharCamera();
      abrirComanda(numero);
    });
  } catch (erro) {
    if(versao!==versaoSessao)return;
    fecharCamera();
    aviso('Câmera indisponível: ' + (erro.message || 'sem permissão') + '. Digite o número.', 'erro');
  }
}

function fecharCamera() {
  if (leitor) { try { leitor.reset(); } catch (e) { /* já parou */ } }
  leitor = null;
  $('camera').hidden = true;
}

// ── Guia do certificado: mostra o do aparelho que está abrindo ───────────

function prepararGuia() {
  const ua = navigator.userAgent || '';
  const iphone = /iPhone|iPad|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  const android = /Android/.test(ua);
  // Chrome, Firefox e Edge do iPhone não instalam perfil: só o Safari.
  const foraDoSafari = iphone && /CriOS|FxiOS|EdgiOS|OPiOS|GSA\//.test(ua);
  $('ajuda-iphone').hidden = android;
  $('ajuda-android').hidden = iphone;
  $('aviso-safari').hidden = !foraDoSafari;
  $('link-perfil-iphone').hidden = foraDoSafari;
}

// ── Ligações ────────────────────────────────────────────────────────────

prepararGuia();
$('operadores').addEventListener('click', event => {
  const botao = event.target.closest('.operador');
  if (botao) escolherOperador(botao);
});
$('pin-form').addEventListener('submit', entrar);
$('btn-sair').addEventListener('click', sair);
$('btn-repetir-saida').addEventListener('click', sair);
$('abrir-form').addEventListener('submit', event => { event.preventDefault(); abrirComanda(numeroDigitado($('numero-comanda').value)); });
$('btn-ler-cartao').addEventListener('click', lerCartao);
$('btn-fechar-camera').addEventListener('click', fecharCamera);
$('comandas-lista').addEventListener('click', event => {
  const card = event.target.closest('.comanda-card');
  if (card) abrirComanda(Number(card.dataset.numero), Number(card.dataset.venda));
});
$('btn-voltar').addEventListener('click', voltarComandas);
$('busca').addEventListener('input', renderResultados);
$('teclas').addEventListener('click', event => {
  const botao = event.target.closest('[data-variacao]');
  if (botao) adicionar(botao.dataset.variacao);
});
$('resultados').addEventListener('click', event => {
  const botao = event.target.closest('[data-variacao]');
  if (botao) adicionar(botao.dataset.variacao);
});
$('pedido').addEventListener('click', event => {
  const menos = event.target.closest('[data-menos]');
  const mais = event.target.closest('[data-mais]');
  if (menos) mudarQuantidade(menos.dataset.menos, -1);
  if (mais) mudarQuantidade(mais.dataset.mais, 1);
});
$('btn-lancar').addEventListener('click', lancar);

// Já entrou antes neste celular? Continua de onde estava.
(async () => {
  try {
    const sessao = await api('/api/auth/celular/sessao');
    trocarSessao({ ru: sessao.ru, nome: sessao.nome });
    await iniciar();
  } catch (erro) {
    if (erro.status !== 401) carregarOperadores();
  }
})();
})();
