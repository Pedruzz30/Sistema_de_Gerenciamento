import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';

execFileSync(process.execPath,['scripts/build-preview.mjs'],{stdio:'inherit'});
const script = await readFile('dist-preview/js/spa-navigation.js','utf8');
const dashboardHtml = await readFile('dist-preview/dashboard.html','utf8');
const estoqueHtml = await readFile('dist-preview/estoque.html','utf8');
for (const page of ["dashboard","estoque","cardapio","fornecedores","notas","caixas","cotacoes","funcionarios","logs"]) {
  const html = await readFile('dist-preview/'+page+'.html','utf8');
  assert.ok(html.includes('/js/spa-navigation.js'),page+' missing SPA router');
}
for (const route of ["dashboard","estoque","cardapio","fornecedores","notas","caixas","cotacoes","funcionarios","logs"]) {
  assert.ok(script.includes(route+'.html'),route+' route missing');
}
assert.ok(script.includes('history.pushState'));
assert.ok(script.includes('window.addEventListener(\'popstate\''));
assert.ok(script.includes('document.addEventListener(\'click\''));
assert.ok(script.includes('credentials: \'same-origin\''));
assert.ok(script.includes('return fallback(href)'));
assert.ok(!script.includes('eval('));
assert.ok(!script.includes('new Function('));
assert.ok(!script.includes('innerHTML = await response.text()'));

const handlers = new Map();
const app = {
  querySelector: () => null
};
const doc = {
  readyState: 'complete',
  title: 'StockOS Dashboard',
  querySelector: selector => selector === '.app > .main.page' ? app :
    selector === '.app > .sidebar' || selector === '#nav-items' ? {} : null,
  body: {children:[],classList:{contains(){return true;}}},
  addEventListener(event,fn){handlers.set(event,fn);}
};
const location = new URL('https://example.com/dashboard.html');
const sandbox = {document:doc,location,window:{},URL,console,Map,Promise};
vm.runInNewContext(script,sandbox);
assert.equal(sandbox.window.StockOSSPA,undefined,'No router when header missing');
// Full runtime navigation requires a browser DOM. This test enforces script
// syntax, preview integration, route allowlist and safe fallback contract.
execFileSync(process.execPath,['--check','dist-preview/js/spa-navigation.js'],{stdio:'inherit'});
execFileSync(process.execPath,['--check','dist-preview/js/dashboard.js'],{stdio:'inherit'});
execFileSync(process.execPath,['--check','dist-preview/js/estoque.js'],{stdio:'inherit'});
for (const route of ["cardapio","fornecedores","notas","caixas","comandas","cotacoes","funcionarios","logs"]) {
  const js = await readFile('dist-preview/js/'+route+'.js','utf8');
  assert.match(js,new RegExp('StockOSPages\\.'+route));
  assert.match(js,/activate\(\)/);
  assert.match(js,/mount:/);
  execFileSync(process.execPath,['--check','dist-preview/js/'+route+'.js'],{stdio:'inherit'});
}
const pdv = await readFile('dist-preview/js/pdv.js','utf8');
assert.match(pdv,/window\.StockOSPDV/);
execFileSync(process.execPath,['--check','dist-preview/js/pdv.js'],{stdio:'inherit'});
const demo = await readFile('dist-preview/js/preview-mock.js','utf8');
for (const route of ["dashboard","estoque","cardapio","fornecedores","notas","caixas","cotacoes","funcionarios","logs"]) assert.match(demo,new RegExp(route));
assert.match(await readFile('dist-preview/js/preview-notes.js','utf8'),/StockOSPreviewHooks\.notas/);
assert.match(await readFile('dist-preview/js/preview-pdv.js','utf8'),/StockOSPreviewHooks\.caixas/);

// Simulate all seven legacy controllers in one JS realm. They must not collide
// on top-level lexical names, and each route must reactivate its own actions.
const ctx = {
  window: { StockOSPages: {} },
  document: { addEventListener() {} },
  location: { pathname: '/dashboard.html' },
  console,
  temPermissao: () => true,
  PERMISSOES: {VER_VENDAS: 'VER_VENDAS', VER_FINANCAS: 'VER_FINANCAS'},
  setTimeout,
  clearTimeout
};
vm.createContext(ctx);
for (const route of ["cardapio","fornecedores","notas","caixas","cotacoes","funcionarios","logs"]) {
  vm.runInContext(await readFile('dist-preview/js/'+route+'.js','utf8'),ctx,{filename:route+'.js'});
  assert.equal(typeof ctx.window.StockOSPages[route]?.mount,'function',route+' missing mount');
  assert.equal(typeof ctx.window.StockOSPages[route]?.activate,'function',route+' missing activation');
}
// Dashboard and Estoque must also be lexically isolated. Without this,
 // their original global function declarations are overwritten by other pages.
const coreCtx = {
  window: { StockOSPages: {} },
  document: { addEventListener() {} },
  location: { pathname: '/logs.html' },
  temPermissao: () => true,
  temAlgumaPermissao: () => true,
  PERMISSOES: { VER_ESTOQUE: 'VER_ESTOQUE', VER_VENDAS: 'VER_VENDAS', VER_FINANCAS: 'VER_FINANCAS' },
  console, setTimeout, clearTimeout
};
vm.createContext(coreCtx);
vm.runInContext(await readFile('dist-preview/js/dashboard.js','utf8'),coreCtx,{filename:'dashboard.js'});
vm.runInContext(await readFile('dist-preview/js/estoque.js','utf8'),coreCtx,{filename:'estoque.js'});
vm.runInContext(await readFile('dist-preview/js/fornecedores.js','utf8'),coreCtx,{filename:'fornecedores.js'});
for (const route of ['dashboard','estoque','fornecedores']) {
  assert.equal(typeof coreCtx.window.StockOSPages[route].activate,'function');
}
coreCtx.window.StockOSPages.estoque.activate();
const originalStockRender = coreCtx.window.renderTabela;
const originalStockLoad = coreCtx.window.carregarProdutos;
coreCtx.window.StockOSPages.fornecedores.activate();
assert.notEqual(coreCtx.window.renderTabela,originalStockRender,
  'Supplier renderer must become active on Fornecedores');
assert.notEqual(coreCtx.window.carregarProdutos,originalStockLoad,
  'Supplier module must not use Estoque loading handler');
coreCtx.window.StockOSPages.estoque.activate();
assert.equal(coreCtx.window.renderTabela,originalStockRender,
  'Returning to Estoque must restore inventory table renderer');
assert.equal(coreCtx.window.carregarProdutos,originalStockLoad,
  'Returning to Estoque must restore inventory API loader');
coreCtx.window.StockOSPages.dashboard.activate();
const originalDashboardRender = coreCtx.window.renderAlertas;
coreCtx.window.StockOSPages.fornecedores.activate();
coreCtx.window.StockOSPages.dashboard.activate();
assert.equal(coreCtx.window.renderAlertas,originalDashboardRender,
  'Dashboard must restore its own handlers after another view');

ctx.window.StockOSPages.fornecedores.activate();
const supplierTable = ctx.window.renderTabela;
ctx.window.StockOSPages.funcionarios.activate();
assert.notEqual(ctx.window.renderTabela,supplierTable,'Duplicate table renderer was not switched');
ctx.window.StockOSPages.fornecedores.activate();
assert.equal(ctx.window.renderTabela,supplierTable,'Supplier handlers failed to restore');
vm.runInContext(await readFile('dist-preview/js/pdv.js','utf8'),ctx,{filename:'pdv.js'});
assert.equal(typeof ctx.window.StockOSPDV.activate,'function');
assert.equal(typeof ctx.window.StockOSPDV.deactivate,'function');
assert.equal(typeof ctx.window.StockOSPDV.mount,'function');
ctx.window.StockOSPDV.activate();
assert.equal(typeof ctx.window.finalizarVendaPDV,'function');

// Router scope is deliberately different in the isolated complete POS demo.
function routerScope(path, preview = false, unified = null) {
  const header = {querySelector: () => ({})};
  const main = {querySelector: selector => selector === '.topbar.header' ? header : {}};
  const document = {
    readyState: 'complete', title: 'StockOS',
    querySelector: selector => selector === '.app > .main.page' ? main : {},
    body: {children: []}, addEventListener() {}
  };
  const location = new URL('https://example.com' + path);
  const window = {STOCKOS_PREVIEW: preview, StockOSUnifiedPreview: unified, addEventListener() {}, scrollY: 0};
  vm.runInNewContext(script, {document, location, window, URL, console, Map, Promise});
  return window.StockOSSPA;
}
assert.ok(routerScope('/comandas.html').routes.includes('comandas'));
assert.equal(routerScope('/comandas.html').current(), 'comandas');
assert.equal(routerScope('/dashboard.html', true).routes.includes('comandas'), false);
assert.deepEqual(Array.from(routerScope('/caixa-completo/caixas.html', true).routes), ['caixas', 'comandas']);
assert.equal(routerScope('/caixa-completo/comandas.html', true).current(), 'comandas');
assert.equal(routerScope('/dashboard.html', true, {cashMode:'main'}).routes.length, 10);
assert.equal(routerScope('/caixa-completo/comandas.html', true, {cashMode:'complete'}).routes.length, 10);
assert.match(script, /comandas-print\.css/);
assert.match(script, /StockOSCodigoBarras/);
assert.match(script, /connection\?\.saveData/);
assert.match(script, /requestIdleCallback/);
assert.match(script, /link\.rel = 'prefetch'/);
assert.match(script, /lastNavigation:/);
assert.match(script, /prefers-reduced-motion/);
assert.match(script, /removeHint\(src\)/);
assert.match(script, /updateSidebarActivePage/);
assert.match(script, /pendingNavigation\?\.id === id/);
const comandas = await readFile('dist-preview/js/comandas.js', 'utf8');
assert.match(comandas, /canDeactivate\(\)/);
assert.match(comandas, /ativacao !== ativacaoVersao/);
console.log('PASS SPA: 10 routes in production, isolated preview, controllers, POS bridge, mocks, fallback and syntax');
