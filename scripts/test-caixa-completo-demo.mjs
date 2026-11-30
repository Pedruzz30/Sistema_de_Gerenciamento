// Teste no navegador da demonstração "Caixa completo" (Netlify): as telas reais do PDV e das
// comandas com o servidor simulado. Precisa da demonstração montada (npm run build:preview) e
// servida em DEMO_URL (padrão http://localhost:5174). Não usa Java nem banco.
import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const BASE = (process.env.DEMO_URL || 'http://localhost:5174').replace(/\/$/, '');
const navegador = await chromium.launch(process.env.PW_CHANNEL ? { channel: process.env.PW_CHANNEL } : {});
const pagina = await (await navegador.newContext({ viewport: { width: 1366, height: 768 }, locale: 'pt-BR', timezoneId: 'America/Sao_Paulo' })).newPage();
pagina.setDefaultTimeout(15000);
const erros = [];
pagina.on('pageerror', erro => erros.push(erro.message));
const texto = async seletor => (await pagina.textContent(seletor) || '').replace(/\s+/g, ' ').trim();
const esperarTexto = (seletor, esperado) => pagina.waitForFunction(([s, t]) => {
  const el = document.querySelector(s);
  return el && el.textContent.replace(/\s+/g, ' ').includes(t);
}, [seletor, esperado]);
const bipar = async codigo => {
  await pagina.waitForFunction(() => document.activeElement && document.activeElement.id === 'pdv-leitura');
  await pagina.keyboard.type(codigo);
  await pagina.keyboard.press('Enter');
};

try {
  // Menu principal e links antigos abrem a mesma tela canônica.
  await pagina.goto(`${BASE}/dashboard.html`, { waitUntil: 'domcontentloaded' });
  await pagina.evaluate(() => {
    window.__mainShell = document.querySelector('.app > .sidebar');
    window.__mainDoc = document;
    document.addEventListener('click', e => {
      if (e.target.closest('#nav-items a')) window.__navClickAt = performance.now();
    }, true);
  });
  const mainStock = await pagina.evaluate(async () => (await (await fetch('/api/produtos')).json()).length);
  await pagina.locator('#nav-items a[href="/comandas.html"]').click();
  await pagina.waitForURL('**/caixa-completo/comandas.html', { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 7' }).waitFor();
  assert.ok(await pagina.evaluate(() => window.__mainDoc === document && window.__mainShell === document.querySelector('.app > .sidebar')), 'Dashboard -> Comandas must retain document and sidebar');
  const firstReady = await pagina.evaluate(async () => {
    await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
    return Math.round(performance.now()-window.__navClickAt);
  });
  console.log('Preview Dashboard -> Comandas: click até cartões e dois frames (ms): '+firstReady);
  const completeOrders = await pagina.evaluate(async () => (await (await fetch('/api/comandas')).json()).map(c=>c.numero));
  assert.deepEqual(completeOrders.sort((a,b)=>a-b),[7,12]);
  // Geometria desktop: quatro indicadores na mesma linha, área operacional larga.
  await pagina.locator('link[data-stockos-comandas-refinement]').waitFor({state:'attached'});
  await pagina.waitForFunction(() => {
    const cards = [...document.querySelectorAll('#comandas-resumo .page-summary-card')];
    return cards.length === 4 && cards.every(c => Math.abs(c.getBoundingClientRect().top - cards[0].getBoundingClientRect().top) < 2);
  });
  assert.ok(await pagina.evaluate(() => document.querySelector('.main-body.content').clientWidth >= document.querySelector('.main.page').clientWidth * .94));
  assert.ok(await pagina.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
  // Cartões ocupam a largura disponível, sem coluna vazia artificial.
  assert.equal(await pagina.locator('.comanda-card-icon svg').count(),2);
  assert.equal(await pagina.locator('.comanda-balance-icon svg').count(),2);
  assert.equal(await pagina.locator('.comandas-insight-icon svg').count(),3);
  assert.ok(await pagina.evaluate(() => {
    const grade=document.querySelector('#comandas-grade');
    const cards=[...grade.querySelectorAll('.comanda-cartao')];
    if(cards.length!==2)return false;
    const rect=grade.getBoundingClientRect(),last=cards[1].getBoundingClientRect();
    const pad=parseFloat(getComputedStyle(grade).paddingRight);
    return Math.abs(rect.right-last.right-pad)<3;
  }), 'Cartões preenchem a grade');
  // Filtros, ordenação e modos operam sobre dados reais do simulador.
  await pagina.locator('[data-comandas-filter="vazias"]').click();
  assert.equal(await pagina.locator('.comanda-cartao').count(),0);
  await pagina.locator('[data-comandas-filter="consumo"]').click();
  assert.equal(await pagina.locator('.comanda-cartao').count(),2);
  assert.equal(await pagina.locator('.comandas-sort-chevron svg').count(),1);
  assert.equal(await pagina.locator('#comandas-ordenacao option').count(),6);
  await pagina.locator('#comandas-ordenacao').focus();
  assert.equal(await pagina.locator('#comandas-ordenacao').evaluate(el => el === document.activeElement),true);
  await pagina.selectOption('#comandas-ordenacao','menor');
  assert.equal(await pagina.locator('.comanda-cartao').first().getAttribute('data-comanda'),'12');
  await pagina.fill('#comandas-busca','c007');
  assert.equal(await pagina.locator('.comanda-cartao').count(),1);
  assert.equal(await pagina.locator('.comanda-cartao').first().getAttribute('data-comanda'),'7');
  await pagina.locator('#comandas-limpar').click();
  assert.equal(await pagina.locator('.comanda-cartao').count(),2);
  await pagina.locator('[data-comandas-view="list"]').click();
  assert.equal(await pagina.locator('#comandas-grade').getAttribute('data-view'),'list');
  await pagina.locator('[data-comandas-view="cards"]').click();
  assert.ok(await pagina.locator('#comandas-detalhe-vazio').isVisible());
  assert.equal(await pagina.locator('.comandas-empty-guide>span').count(),3);
  assert.equal(await pagina.locator('#comandas-detalhe-conteudo').isVisible(),false);
  await pagina.locator('.comanda-cartao[data-comanda="7"]').click();
  await esperarTexto('#comandas-detalhe-titulo','Comanda 7');
  assert.equal(await pagina.locator('#comandas-detalhe-vazio').isVisible(),false);
  assert.equal(await pagina.locator('.comandas-line-qty').count(),2);
  await esperarTexto('#comandas-detail-line-count','2 linhas');
  await esperarTexto('#comandas-detalhe-total','R$ 34,00');
  assert.equal(await pagina.locator('.comandas-detail-action-arrow svg').count(),1);
  await pagina.context().grantPermissions(['clipboard-read','clipboard-write']);
  await pagina.locator('#comandas-copiar').click();
  assert.match(await pagina.evaluate(() => navigator.clipboard.readText()),/Comanda 7[\s\S]*Total do consumo: R\$\s*34,00/);
  await pagina.emulateMedia({media:'print'});
  assert.equal(await pagina.locator('.comandas-lista-card').isVisible(),false);
  assert.equal(await pagina.locator('#btn-cobrar-comanda').isVisible(),false);
  assert.equal(await pagina.locator('.comandas-print-only').isVisible(),true);
  assert.equal(await pagina.locator('#comandas-detalhe-titulo').isVisible(),true);
  await pagina.emulateMedia({media:'screen'});
  await esperarTexto('#comandas-ticket-medio','R$ 31,99');
  await esperarTexto('#comandas-maior-consumo','R$ 34,00');
  await pagina.setViewportSize({width:390,height:844});
  await pagina.waitForFunction(() => {
    const cards = [...document.querySelectorAll('#comandas-resumo .page-summary-card')];
    return cards.length === 4 && Math.abs(cards[0].getBoundingClientRect().top-cards[1].getBoundingClientRect().top)<2 && cards[2].getBoundingClientRect().top>cards[0].getBoundingClientRect().top;
  });
  assert.ok(await pagina.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
  await pagina.locator('.comanda-cartao', {hasText:'Comanda 7'}).click();
  await esperarTexto('#comandas-detalhe-titulo','Comanda 7');
  assert.equal(await pagina.locator('#btn-cobrar-comanda').isEnabled(),true);
  await pagina.locator('#btn-cobrar-comanda').scrollIntoViewIfNeeded();
  assert.ok(await pagina.evaluate(() => {
    const el = document.querySelector('#btn-cobrar-comanda');
    const r = el.getBoundingClientRect();
    const hit = document.elementFromPoint(r.left + r.width/2, r.top + r.height/2);
    return r.top >= 0 && r.bottom <= innerHeight && (hit === el || el.contains(hit));
  }), 'Cobrança no celular deve estar visível e sem sobreposição');
  // Mobile sidebar transitions must retain the same document too.
  await pagina.locator('.sidebar-toggle').click();
  await pagina.locator('#nav-items a[href="/dashboard.html"]').click();
  await pagina.waitForURL('**/dashboard.html');
  await pagina.waitForFunction(() => window.StockOSSPA?.current() === 'dashboard');
  assert.ok(await pagina.evaluate(() => window.__mainDoc === document && window.__mainShell === document.querySelector('.app > .sidebar')));
  assert.equal(await pagina.evaluate(async () => (await (await fetch('/api/produtos')).json()).length),mainStock);
  assert.equal(await pagina.locator('#caixa-completo-faixa').count(),0);
  await pagina.locator('.sidebar-toggle').click();
  await pagina.locator('#nav-items a[href="/comandas.html"]').click();
  await pagina.waitForURL('**/caixa-completo/comandas.html');
  await pagina.locator('.comanda-cartao[data-comanda="7"]').waitFor();
  assert.ok(await pagina.evaluate(() => window.__mainDoc === document));
  await pagina.setViewportSize({width:1366,height:768});
  const samples = [];
  for (const route of ['estoque','comandas','caixas','comandas','dashboard','comandas']) {
    const href = '/' + route + '.html';
    const link = pagina.locator('#nav-items a[href="'+href+'"]');
    const group = link.locator('xpath=ancestor::details');
    if (await group.count() && !(await group.evaluate(el=>el.open))) await group.locator('summary').click();
    await link.click();
    await pagina.waitForFunction(route => window.StockOSSPA?.current() === route,route);
    if (route === 'comandas') await pagina.locator('.comanda-cartao[data-comanda="7"]').waitFor();
    if (route === 'estoque') await pagina.locator('#tabela-produtos tr').first().waitFor();
    if (route === 'caixas') await pagina.locator('#caixas-grid button:has-text("PDV")').first().waitFor();
    assert.ok(await pagina.evaluate(() => window.__mainDoc === document && window.__mainShell === document.querySelector('.app > .sidebar')));
    assert.equal(await pagina.locator('#caixa-completo-faixa').count(),route==='comandas'?1:0);
    samples.push(await pagina.evaluate(async route => {
      await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
      return {route, clickToFramesMs:Math.round(performance.now()-window.__navClickAt), ...window.StockOSSPA.lastNavigation()};
    },route));
  }
  await pagina.locator('#nav-items a[href="/comandas.html"]').click();
  assert.ok(await pagina.evaluate(() => window.__mainDoc === document),'Click on current Comandas alias must not reload');
  console.log('Preview cross-module navigation (ms): '+JSON.stringify(samples));
  await pagina.goto(`${BASE}/comandas-demo.html`, { waitUntil: 'domcontentloaded' });
  await pagina.waitForURL('**/caixa-completo/comandas.html', { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 7' }).waitFor();
  await pagina.goto(`${BASE}/dashboard.html`, { waitUntil: 'domcontentloaded' });
  await pagina.locator('.caixa-completo-entry a[href="/caixa-completo/comandas.html"]').click();
  await pagina.waitForURL('**/caixa-completo/comandas.html', { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 7' }).waitFor();
  // O PDV simplificado permanece separado e o atalho de caixa completo continua.
  await pagina.goto(`${BASE}/dashboard.html`, { waitUntil: 'domcontentloaded' });
  await pagina.click('.caixa-completo-entry a[href="/caixa-completo/"]');
  await pagina.waitForURL('**/caixa-completo/caixas.html', { waitUntil: 'domcontentloaded' });
  await pagina.waitForSelector('#caixa-completo-faixa');
  // Menu completo: a navegação normal permanece disponível, sem misturar simuladores.
  await pagina.waitForFunction(() => {
    const nav = document.getElementById('nav-items');
    return !!nav?.querySelector('a[href="/dashboard.html"]') &&
      !!nav.querySelector('a[href="/caixa-completo/caixas.html"]') &&
      !!nav.querySelector('a[href="/caixa-completo/comandas.html"]');
  });
  const navLinks = await pagina.locator('#nav-items a').evaluateAll(links => links.map(a => a.getAttribute('href')));
  for (const href of ['/dashboard.html','/caixa-completo/caixas.html','/caixa-completo/comandas.html','/estoque.html','/cardapio.html','/fornecedores.html','/notas.html','/cotacoes.html','/funcionarios.html','/logs.html']) {
    assert.equal(navLinks.filter(x => x === href).length,1, 'Link de menu: '+href);
  }
  assert.ok(await pagina.locator('#nav-items details[data-nav-group]').evaluateAll(groups => groups.every(g => !!g.querySelector('a.nav-item'))));
  // The two complete POS views must share the same document and sidebar.
  await pagina.evaluate(() => { window.__spaSidebar = document.querySelector('.app > .sidebar'); window.__spaNavLink = document.querySelector('#nav-items a[href="/caixa-completo/comandas.html"]'); });
  await pagina.locator('#nav-items a[href="/caixa-completo/comandas.html"]').click();
  await pagina.waitForURL('**/caixa-completo/comandas.html');
  await pagina.locator('.comanda-cartao[data-comanda="7"]').waitFor();
  assert.ok(await pagina.evaluate(() => window.__spaSidebar === document.querySelector('.app > .sidebar')));
  assert.equal(await pagina.evaluate(() => window.StockOSSPA.current()), 'comandas');
  assert.equal(await pagina.evaluate(() => window.StockOSSPA.lastNavigation()?.route), 'comandas');
  assert.equal(await pagina.locator('.main.page').getAttribute('aria-busy'), null);
  assert.equal(await pagina.locator('link[rel="stylesheet"][href="/css/comandas-print.css"]').count(), 1);
  assert.equal(await pagina.locator('link[rel="prefetch"][href="/css/comandas-print.css"]').count(), 0);
  assert.ok(await pagina.evaluate(() => window.__spaNavLink === document.querySelector('#nav-items a[href="/caixa-completo/comandas.html"]')));
  await pagina.fill('#comandas-busca', 'c007');
  await pagina.locator('#nav-items a[href="/caixa-completo/caixas.html"]').click();
  await pagina.waitForURL('**/caixa-completo/caixas.html');
  await pagina.locator('#caixas-grid button:has-text("PDV")').first().waitFor();
  assert.ok(await pagina.evaluate(() => window.__spaSidebar === document.querySelector('.app > .sidebar')));
  await pagina.goBack({waitUntil:'commit'});
  await pagina.waitForFunction(() => window.StockOSSPA?.current() === 'comandas');
  assert.equal(await pagina.locator('#comandas-busca').inputValue(), 'c007');
  assert.equal(await pagina.evaluate(() => window.StockOSSPA.lastNavigation()?.cached), true);
  assert.equal(await pagina.locator('.comanda-cartao').count(), 1);
  await pagina.goForward({waitUntil:'commit'});
  await pagina.waitForFunction(() => window.StockOSSPA?.current() === 'caixas');
  assert.ok(await pagina.evaluate(() => window.__spaSidebar === document.querySelector('.app > .sidebar')));
  // Dashboard uses the main simulator in the same document; returning to full cash preserves its own data.
  await pagina.locator('#nav-items a[href="/dashboard.html"]').click();
  await pagina.waitForURL('**/dashboard.html', { waitUntil: 'domcontentloaded' });
  await pagina.locator('.caixa-completo-entry a[href="/caixa-completo/"]').waitFor();
  assert.equal(await pagina.locator('#caixa-completo-faixa').count(),0);
  assert.ok(await pagina.evaluate(() => window.__spaSidebar === document.querySelector('.app > .sidebar')));
  assert.equal(await pagina.evaluate(async () => (await (await fetch('/api/produtos')).json()).length),mainStock);
  await pagina.locator('.caixa-completo-entry a[href="/caixa-completo/"]').click();
  await pagina.waitForURL('**/caixa-completo/caixas.html', { waitUntil: 'domcontentloaded' });
  await pagina.waitForSelector('#caixa-completo-faixa');

  // Venda de balcão pelo PDV real: leitor, multiplicador, dinheiro e troco.
  await pagina.locator('button:has-text("PDV")').first().click();
  await pagina.waitForSelector('#modal-pdv.open');
  await esperarTexto('#pdv-produtos-grid', 'Skol lata');
  // Verify opaque light surfaces and actual rendered foreground/background contrast.
  await pagina.locator('link[data-stockos-caixas-refinement]').waitFor({state:'attached'});
  await pagina.waitForFunction(() => {
    const shell = document.querySelector('#pdv-shell');
    return shell && getComputedStyle(shell).backgroundImage === 'none';
  });
  const contrast = await pagina.evaluate(() => {
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 1;
    const ctx = canvas.getContext('2d',{willReadFrequently:true});
    const rgb = color => { ctx.clearRect(0,0,1,1);ctx.fillStyle=color;ctx.fillRect(0,0,1,1);return Array.from(ctx.getImageData(0,0,1,1).data); };
    const lum = rgba => rgba.slice(0,3).map(x => {const v=x/255;return v<=.04045?v/12.92:((v+.055)/1.055)**2.4;}).reduce((s,v,i)=>s+v*[.2126,.7152,.0722][i],0);
    const pairs = [['.pdv-scan__label','.pdv-scan'],['.pdv-category-tab--active','.pdv-category-tab--active'],['.pdv-card__title','.pdv-card'],['.pdv-card__price','.pdv-card'],['.pdv-card__pill--stock','.pdv-card__pill--stock'],['.pdv-cart-title','.pdv-cart-header'],['.pdv-summary-label--total','.pdv-cart-footer'],['.pdv-summary-value--total','.pdv-cart-footer'],['#btn-pdv-finalizar','#btn-pdv-finalizar']];
    return pairs.map(([fg,bg]) => {
      const el=document.querySelector('#pdv-shell '+fg), surface=document.querySelector('#pdv-shell '+bg);
      if(!el||!surface)return {fg,ratio:0,opaque:false};
      const a=rgb(getComputedStyle(el).color), b=rgb(getComputedStyle(surface).backgroundColor);
      const l1=lum(a),l2=lum(b);
      return {fg,ratio:(Math.max(l1,l2)+.05)/(Math.min(l1,l2)+.05),opaque:b[3]===255};
    });
  });
  // Disabled payment button has reduced opacity; this checks its base palette.
  for (const entry of contrast) assert.ok(entry.opaque && entry.ratio>=4.5, 'Contraste PDV '+entry.fg+': '+entry.ratio);

  assert.equal(await pagina.locator('#pdv-work-balcao').isVisible(),true);
  assert.equal(await pagina.locator('#pdv-work-desconto').isDisabled(),true);
  await pagina.locator('.pdv-work-action:has-text("Comandas")').click();
  await pagina.waitForSelector('#modal-pdv-comandas.open');
  await pagina.keyboard.press('Escape');
  await pagina.locator('.pdv-work-action:has-text("Vendas")').click();
  await pagina.waitForSelector('#modal-pdv-vendas.open');
  await pagina.keyboard.press('Escape');
  await pagina.locator('#pdv-work-variacao').click();
  assert.equal(await pagina.locator('#pdv-work-variacao').getAttribute('aria-pressed'),'true');
  await pagina.locator('#pdv-work-variacao').click();
  assert.equal(await pagina.locator('#pdv-work-variacao').getAttribute('aria-pressed'),'false');
  await pagina.waitForFunction(() => {
    const grid=document.querySelector('#pdv-produtos-grid');
    const shell=document.querySelector('#pdv-shell');
    return grid.clientHeight>=170 && shell.scrollWidth<=shell.clientWidth+1;
  });
  await pagina.focus('#pdv-leitura');
  await bipar('2*7891000100103');
  await esperarTexto('#pdv-total', 'R$ 9,00');
  assert.equal(await pagina.locator('#pdv-work-desconto').isEnabled(),true);
  await esperarTexto('.pdv-work-qty','2 ×');
  await esperarTexto('#pdv-carrinho-qtd','2 itens');
  await bipar('7891000101001');
  await esperarTexto('#pdv-total', 'R$ 14,50');
  await pagina.keyboard.press('F10');
  await pagina.waitForFunction(() => document.activeElement && document.activeElement.id === 'pdv-pag-recebido');
  // Enter in a payment-method button activates only the focused control.
  await pagina.locator('[data-forma-pdv="PIX"]').focus();
  await pagina.keyboard.press('Enter');
  assert.equal(await pagina.locator('[data-forma-pdv="PIX"]').getAttribute('aria-pressed'),'true');
  await esperarTexto('#pdv-total','R$ 14,50');
  await pagina.keyboard.press('F5');
  await pagina.locator('#pdv-pag-notas button', {hasText:'R$ 20'}).click();
  await esperarTexto('.pdv-troco', 'R$ 5,50');
  assert.equal(await pagina.locator('#pdv-pag-recebido').inputValue(),'20.00');
  await pagina.keyboard.press('Enter');
  await esperarTexto('#alert-pdv', 'Venda de R$ 14,50 registrada');
  assert.equal(await pagina.locator('#modal-pdv.open').count(), 1, 'O PDV continua aberto para o próximo cliente');

  // Comanda pelo número e tecla rápida.
  await pagina.focus('#pdv-leitura');
  await bipar('c7');
  await esperarTexto('#pdv-comanda-label', 'Comanda 7 · Carlos');
  assert.equal(await pagina.locator('#pdv-work-balcao').isVisible(),false);
  await esperarTexto('#pdv-total', 'R$ 34,00');
  await pagina.keyboard.press('Alt+1');
  await esperarTexto('#pdv-total', 'R$ 44,00');
  await pagina.keyboard.press('Escape');
  await esperarTexto('#alert-pdv', 'Comanda 7 · Carlos guardada');

  // Tela Comandas, Nova comanda e Cobrar no caixa (no Pix).
  await pagina.goto(`${BASE}/caixa-completo/comandas.html`, { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 7' }).waitFor();
  assert.ok((await texto('.comanda-cartao:has-text("Comanda 7")')).includes('R$ 44,00'));
  await pagina.click('#btn-nova-comanda');
  await pagina.waitForSelector('#modal-nova-comanda.open');
  await pagina.fill('#nova-comanda-numero', '30');
  await pagina.fill('#nova-comanda-cliente', '  Marina   Souza ');
  await pagina.press('#nova-comanda-cliente', 'Enter');
  await pagina.waitForURL(/\/caixa-completo\/caixas\.html/, { waitUntil: 'domcontentloaded' });
  await esperarTexto('#pdv-comanda-label', 'Comanda 30 · Marina Souza');
  await pagina.keyboard.press('Escape');
  await pagina.goto(`${BASE}/caixa-completo/comandas.html`, { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 12' }).click();
  await esperarTexto('#comandas-detalhe-titulo', 'Comanda 12');
  await pagina.click('#btn-cobrar-comanda');
  await pagina.waitForSelector('#modal-pdv.open');
  await esperarTexto('#pdv-comanda-label', 'Comanda 12');
  await pagina.keyboard.press('F10');
  await pagina.waitForSelector('#pdv-pagamento:not([hidden])');
  await pagina.keyboard.press('F6');
  await pagina.keyboard.press('Enter');
  await esperarTexto('#alert-pdv', 'Comanda 12 paga');

  await pagina.goto(`${BASE}/caixa-completo/comandas.html`, { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 30' }).waitFor();
  // Busca pelo nome e troca o nome pela tela Comandas.
  await pagina.fill('#comandas-busca', 'marina');
  assert.equal(await pagina.locator('.comanda-cartao').count(), 1, 'A busca pelo nome acha só a comanda da Marina');
  await pagina.click('.comanda-cartao:has-text("Marina Souza")');
  await esperarTexto('#comandas-detalhe-cliente', 'Marina Souza');
  await pagina.fill('#comandas-nome-input', 'Marina');
  await pagina.click('#btn-salvar-nome');
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 30' }).filter({ hasText: 'Marina' }).filter({ hasNotText: 'Souza' }).waitFor();
  await pagina.fill('#comandas-busca', '');
  await pagina.locator('[data-comandas-filter="vazias"]').click();
  assert.equal(await pagina.locator('.comanda-cartao').count(),1);
  assert.equal(await pagina.locator('.comanda-cartao').first().getAttribute('data-comanda'),'30');
  await pagina.locator('.comanda-cartao[data-comanda="30"]').click();
  await esperarTexto('#comandas-acao-pdv','Lançar no caixa');
  await pagina.locator('#comandas-limpar').click();

  // Recomeçar (na faixa do topo) volta aos dados de exemplo.
  // Na tela Comandas, que se atualiza sozinha: uma atualização no meio não pode desfazer o Recomeçar.
  await pagina.evaluate(() => { for (let i = 0; i < 5; i++) fetch('/api/comandas'); });
  await pagina.click('#caixa-completo-recomecar');
  await pagina.waitForURL('**/caixa-completo/caixas.html', { waitUntil: 'domcontentloaded' });
  await pagina.goto(`${BASE}/caixa-completo/comandas.html`, { waitUntil: 'domcontentloaded' });
  await pagina.locator('.comanda-cartao', { hasText: 'Comanda 12' }).waitFor();
  assert.ok((await texto('.comanda-cartao:has-text("Comanda 7")')).includes('R$ 34,00'), 'Recomeçar restaura as comandas de exemplo');
  assert.equal(await pagina.locator('.comanda-cartao', { hasText: 'Comanda 30' }).count(), 0, 'Recomeçar tira a comanda criada no teste');

  // Escala: cria 25 cartões vazios no simulador, sem tocar em dados reais.
  await pagina.evaluate(async () => {
    for (let n=100;n<125;n++) {
      const resp=await fetch('/api/comandas/'+n+'/abrir',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({cliente:'Teste '+n})});
      if(!resp.ok) throw Error('Falha ao preparar paginação');
    }
    await window.carregarComandas();
  });
  assert.equal(await pagina.locator('.comanda-cartao').count(),24);
  await esperarTexto('#comandas-pagina','Página 1 de 2');
  await pagina.locator('#comandas-proxima').click();
  assert.equal(await pagina.locator('.comanda-cartao').count(),3);
  await esperarTexto('#comandas-pagina','Página 2 de 2');
  await pagina.fill('#comandas-busca','c124');
  assert.equal(await pagina.locator('.comanda-cartao').count(),1);
  assert.equal(await pagina.locator('.comanda-cartao').first().getAttribute('data-comanda'),'124');
  assert.equal(await pagina.locator('#comandas-pagination').isVisible(),false);
  await pagina.locator('#caixa-completo-recomecar').click();
  await pagina.waitForURL('**/caixa-completo/caixas.html', {waitUntil:'domcontentloaded'});
  // A demonstração antiga não foi trocada.
  await pagina.goto(`${BASE}/caixas.html`, { waitUntil: 'domcontentloaded' });
  assert.equal(await pagina.locator('script[src="/js/preview-pdv.js"]').count(), 1, 'O PDV simulado do amigo continua em /caixas.html');

  assert.deepEqual(erros, [], 'Sem erro de JavaScript nas telas');
  console.log('PASS caixa completo: venda com troco, comanda por número, tecla rápida, Nova comanda, Cobrar no caixa e Recomeçar.');
} catch (erro) {
  await pagina.screenshot({ path: 'caixa-completo-falha.png' }).catch(() => {});
  console.error(erro);
  process.exitCode = 1;
} finally {
  await navegador.close();
}
