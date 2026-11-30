import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile, access } from 'node:fs/promises';
import { join } from 'node:path';
execFileSync(process.execPath,['scripts/build-preview.mjs'],{stdio:'inherit'});
for (const p of ['login.html','dashboard.html','estoque.html','cardapio.html','caixas.html','js/preview-scale.js','js/preview-beverages.js','js/preview-mock.js','js/preview-notes.js','js/preview-pdv.js','js/preview-cardapio.js','js/preview-design-review.js','js/spa-navigation.js','css/palette-original.css','_redirects','_headers']) {
  await access(join('dist-preview',p));
}
const html=await readFile('dist-preview/dashboard.html','utf8');
const original=await readFile('src/main/resources/static/dashboard.html','utf8');
const canonicalCss=await readFile('src/main/resources/static/app.css','utf8');
const previewCss=await readFile('dist-preview/app.css','utf8');
assert.equal(canonicalCss,previewCss,'CSS must use canonical frontend');
assert.equal(await readFile('src/main/resources/static/js/dashboard.js','utf8'),
  (await readFile('dist-preview/js/dashboard.js','utf8')).replace(/\n\/\* preview-scope \*\/ const fetch = [^\n]+/,'') ,
  'Dashboard JS must come from canonical frontend');
assert.equal(original.slice(original.indexOf('<body')),
  html.slice(html.indexOf('<body')).replace(/<div class="caixa-completo-entry"[\s\S]*?<\/div>/, ''),
  'Dashboard body must remain canonical, except the mock-only shortcut');
assert.ok(html.includes('/js/preview-scale.js'),'Scale fixture injection absent');
assert.ok(html.includes('/js/preview-beverages.js'),'Beverage fixture injection absent');
assert.ok(html.indexOf('/js/preview-beverages.js') < html.indexOf('/js/preview-mock.js'),'Beverage fixture must initialize before mock');
assert.ok(html.indexOf('/js/preview-scale.js') < html.indexOf('/js/preview-mock.js'),'Volume fixture must initialize before mock');
assert.ok(html.includes('/js/preview-mock.js'),'Mock injection absent');
assert.ok(!html.includes('/js/preview-notes.js'),'Notes demo should not run on dashboard');
assert.ok(!html.includes('/js/preview-pdv.js'),'PDV demo should not run on dashboard');
assert.ok(!html.includes('/js/preview-cardapio.js'),'Cardápio demo should not run on dashboard');
for (const [page, mock] of [
  ['notas.html','preview-notes.js'],
  ['caixas.html','preview-pdv.js'],
  ['cardapio.html','preview-cardapio.js']
]) assert.match(await readFile('dist-preview/'+page,'utf8'),new RegExp('/js/'+mock.replace('.','\\.') ));
assert.doesNotMatch(html,/chart\.umd\.min\.js/,'Chart.js must load on demand');
assert.ok(html.includes('/js/preview-design-review.js'),'Design review injection absent');
assert.ok(html.includes('/js/spa-navigation.js'),'SPA pilot missing from Dashboard');
assert.ok((await readFile('dist-preview/estoque.html','utf8')).includes('/js/spa-navigation.js'),'SPA pilot missing from Estoque');
assert.ok(!html.includes('/css/dashboard-refinement.css'),'Preview should only apply refinements in new design');
assert.ok((await readFile('dist-preview/css/stockos-design.bundle.css','utf8')).includes('/* StockOS CSS: compat.css */'));
assert.ok(!original.includes('/js/preview-scale.js'),'Volume demo leaked into real Java frontend');
assert.ok(!original.includes('/js/preview-beverages.js'),'Beverage demo leaked into Java frontend');
assert.ok(!original.includes('/js/preview-mock.js'),'Mock leaked into real Java frontend');
assert.ok(!original.includes('/js/preview-notes.js'),'Invoice mock leaked into Java frontend');
assert.ok(!original.includes('/js/preview-pdv.js'),'PDV mock leaked into Java frontend');
assert.ok(!original.includes('/js/preview-cardapio.js'),'Menu mock leaked into Java frontend');
assert.ok(!original.includes('/js/preview-design-review.js'),'Design preview leaked into Java frontend');
const palette=await readFile('dist-preview/css/palette-original.css','utf8');
assert.ok(palette.includes('--paper: oklch('));
assert.ok(palette.includes('--accent: oklch('));
assert.ok(!html.includes('Turno ativo · 26 abr 2026'),'Stale dashboard date');
const demoComandas=await readFile('dist-preview/comandas-legado.html','utf8');
assert.match(demoComandas,/comandas-demo-model.js/);
assert.doesNotMatch(html,/comandas-demo-entry|href="\/comandas-demo\.html"/,'Não divulgar o simulador legado como tela principal');
assert.doesNotMatch(original,/comandas-demo-entry/);
const routes=await readFile('dist-preview/_redirects','utf8');
assert.match(routes,/^\/dashboard \/dashboard.html 200$/m);
assert.match(routes,/^\/estoque \/estoque.html 200$/m);
// Menu, links antigos e rotas curtas devem chegar ao mesmo simulador completo.
for (const alias of ['comandas.html','comandas-demo.html']) {
  const redirect=await readFile('dist-preview/'+alias,'utf8');
  assert.match(redirect,/location\.replace\("\/caixa-completo\/comandas\.html"\)/);
  assert.doesNotMatch(redirect,/comandas-demo-model\.js/);
}
assert.match(routes,/^\/comandas-demo \/caixa-completo\/comandas\.html 302$/m);
assert.match(routes,/^\/comandas \/caixa-completo\/comandas\.html 302$/m);
assert.match(routes,/^\/comandas-legado \/comandas-legado\.html 200$/m);
const caixaPreview=await readFile('dist-preview/caixas.html','utf8');
assert.doesNotMatch(caixaPreview,/comandas-demo-entry|href="\/comandas-demo\.html"/);
assert.match(caixaPreview,/href="\/caixa-completo\/comandas\.html"/);
// Caixa completo: as telas reais com o servidor simulado, numa pasta à parte.
for (const pagina of ['caixas.html','comandas.html']) {
  const completo = await readFile(join('dist-preview','caixa-completo',pagina),'utf8');
  assert.match(completo,/window.StockOSUnifiedPreview = \{cashMode:"complete"\}/);
  assert.ok(completo.indexOf('/js/preview-mock.js') < completo.indexOf('/js/preview-caixa-completo.js'));
  assert.ok(completo.indexOf('/js/preview-caixa-completo.js') < completo.indexOf('/js/shared.js'));
  assert.match(completo,/href="\/app.css"/);
  assert.match(completo,/src="\/js\/preview-design-review\.js"/,'Redesign compartilhado no caixa completo');
  assert.doesNotMatch(completo,/preview-pdv.js/,'PDV simplificado não inicia no caixa completo');
  if (pagina === 'comandas.html') assert.doesNotMatch(completo,/href="\/css\/comandas-refinement\.css"/,'Refinamento inserido após a paleta');
}
assert.match(html,/caixa-completo-entry/,'Atalho para o caixa completo no Dashboard da demonstração');
assert.match(html,/href="\/caixa-completo\/comandas\.html"/,'Acesso direto às comandas completas');
assert.match(html,/Ambiente fictício independente/,'Deixar explícito que os simuladores não compartilham dados');
assert.match(routes,/^\/caixa-completo \/caixa-completo\/caixas.html 200$/m);
assert.doesNotMatch(await readFile('src/main/resources/static/caixas.html','utf8'),/preview-caixa-completo/,'Simulador nunca no sistema Java');
for(const f of ['saas-admin.html','saas-comandas.html','application.properties']) {
  await assert.rejects(access(join('dist-preview',f)));
}
const mock=await readFile('dist-preview/js/preview-mock.js','utf8');
assert.ok(mock.includes('DEMONSTRAÇÃO · dados fictícios'));
assert.ok(mock.includes('Função indisponível nesta demonstração'));
for(const file of ['scripts/build-preview.mjs','dist-preview/js/comandas-demo.js','dist-preview/js/comandas-demo-model.js','dist-preview/js/preview-scale.js','dist-preview/js/preview-beverages.js','dist-preview/js/preview-mock.js','dist-preview/js/preview-notes.js','dist-preview/js/preview-pdv.js','dist-preview/js/preview-cardapio.js','dist-preview/js/preview-design-review.js','dist-preview/js/dashboard.js','dist-preview/js/estoque.js', 'dist-preview/js/spa-navigation.js']) {
  execFileSync(process.execPath,['--check',file],{stdio:'inherit'});
}
console.log('PASS: preview isolado, navegação, fontes canônicas e JS');

await access('dist-preview/css/comandas-refinement.css');
assert.match(await readFile('dist-preview/js/preview-design-review.js','utf8'),/\/css\/comandas-refinement\.css/);
assert.match(await readFile('src/main/resources/static/comandas.html','utf8'),/href="\/css\/comandas-refinement\.css"/);
