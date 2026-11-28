import { isolatePreviewTest } from './preview-workspace.mjs';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile, access } from 'node:fs/promises';
import { join } from 'node:path';
const previewDir = isolatePreviewTest();
execFileSync(process.execPath,['scripts/build-preview.mjs'],{stdio:'inherit'});
for (const p of ['login.html','dashboard.html','estoque.html','cardapio.html','caixas.html','js/preview-scale.js','js/preview-beverages.js','js/preview-mock.js','js/preview-notes.js','js/preview-pdv.js','js/preview-cardapio.js','js/preview-design-review.js','js/spa-navigation.js','css/palette-original.css','_redirects','_headers']) {
  await access(join(previewDir,p));
}
const html=await readFile(previewDir + '/dashboard.html','utf8');
const original=await readFile('src/main/resources/static/dashboard.html','utf8');
const canonicalCss=await readFile('src/main/resources/static/app.css','utf8');
const previewCss=await readFile(previewDir + '/app.css','utf8');
assert.equal(canonicalCss,previewCss,'CSS must use canonical frontend');
assert.equal(await readFile('src/main/resources/static/js/dashboard.js','utf8'),
  await readFile(previewDir + '/js/dashboard.js','utf8'),
  'Dashboard JS must come from canonical frontend');
assert.equal(original.slice(original.indexOf('<body')),
  html.slice(html.indexOf('<body')).replace(/<div class="comandas-demo-entry"[\s\S]*?<\/div>/, '').replace(/<div class="caixa-completo-entry"[\s\S]*?<\/div>/, ''),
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
]) assert.match(await readFile(previewDir + '/'+page,'utf8'),new RegExp('/js/'+mock.replace('.','\\.') ));
assert.doesNotMatch(html,/chart\.umd\.min\.js/,'Chart.js must load on demand');
assert.ok(html.includes('/js/preview-design-review.js'),'Design review injection absent');
assert.ok(html.includes('/js/spa-navigation.js'),'SPA pilot missing from Dashboard');
assert.ok((await readFile(previewDir + '/estoque.html','utf8')).includes('/js/spa-navigation.js'),'SPA pilot missing from Estoque');
assert.ok(!html.includes('/css/dashboard-refinement.css'),'Preview should only apply refinements in new design');
assert.ok((await readFile(previewDir + '/css/stockos-design.bundle.css','utf8')).includes('/* StockOS CSS: compat.css */'));
assert.ok(!original.includes('/js/preview-scale.js'),'Volume demo leaked into real Java frontend');
assert.ok(!original.includes('/js/preview-beverages.js'),'Beverage demo leaked into Java frontend');
assert.ok(!original.includes('/js/preview-mock.js'),'Mock leaked into real Java frontend');
assert.ok(!original.includes('/js/preview-notes.js'),'Invoice mock leaked into Java frontend');
assert.ok(!original.includes('/js/preview-pdv.js'),'PDV mock leaked into Java frontend');
assert.ok(!original.includes('/js/preview-cardapio.js'),'Menu mock leaked into Java frontend');
assert.ok(!original.includes('/js/preview-design-review.js'),'Design preview leaked into Java frontend');
const palette=await readFile(previewDir + '/css/palette-original.css','utf8');
assert.ok(palette.includes('--paper: oklch('));
assert.ok(palette.includes('--accent: oklch('));
assert.ok(!html.includes('Turno ativo · 26 abr 2026'),'Stale dashboard date');
const demoComandas=await readFile(previewDir + '/comandas-demo.html','utf8');
assert.match(demoComandas,/comandas-demo-model.js/);
assert.match(html,/comandas-demo-entry/);
assert.doesNotMatch(original,/comandas-demo-entry/);
const routes=await readFile(previewDir + '/_redirects','utf8');
assert.match(routes,/^\/dashboard \/dashboard.html 200$/m);
assert.match(routes,/^\/estoque \/estoque.html 200$/m);
assert.match(routes,/^\/comandas-demo \/comandas-demo.html 200$/m);
// O "Comandas" do menu (página do sistema real) leva às comandas demonstrativas.
assert.match(await readFile(previewDir + '/comandas.html','utf8'),/comandas-demo\.html/);
assert.match(routes,/^\/comandas \/comandas-demo.html 200$/m);
// Caixa completo: as telas reais com o servidor simulado, numa pasta à parte.
for (const pagina of ['caixas.html','comandas.html']) {
  const completo = await readFile(join(previewDir,'caixa-completo',pagina),'utf8');
  assert.match(completo,/<head>\n<script src="\/js\/preview-caixa-completo.js"><\/script>/,'Simulador antes de tudo em '+pagina);
  assert.match(completo,/href="\/app.css"/);
  assert.match(completo,/src="\/js\/preview-design-review\.js"/,'Redesign compartilhado no caixa completo');
  assert.doesNotMatch(completo,/preview-mock.js|preview-pdv.js/,'Sem a simulação antiga em '+pagina);
}
assert.match(html,/caixa-completo-entry/,'Atalho para o caixa completo no Dashboard da demonstração');
assert.match(html,/href="\/caixa-completo\/comandas\.html"/,'Acesso direto às comandas completas');
assert.match(html,/Ambiente fictício independente/,'Deixar explícito que os simuladores não compartilham dados');
assert.match(routes,/^\/caixa-completo \/caixa-completo\/caixas.html 200$/m);
assert.doesNotMatch(await readFile('src/main/resources/static/caixas.html','utf8'),/preview-caixa-completo/,'Simulador nunca no sistema Java');
for(const f of ['saas-admin.html','saas-comandas.html','application.properties']) {
  await assert.rejects(access(join(previewDir,f)));
}
const mock=await readFile(previewDir + '/js/preview-mock.js','utf8');
assert.ok(mock.includes('DEMONSTRAÇÃO · dados fictícios'));
assert.ok(mock.includes('Função indisponível nesta demonstração'));
for(const file of ['scripts/build-preview.mjs',previewDir + '/js/comandas-demo.js',previewDir + '/js/comandas-demo-model.js',previewDir + '/js/preview-scale.js',previewDir + '/js/preview-beverages.js',previewDir + '/js/preview-mock.js',previewDir + '/js/preview-notes.js',previewDir + '/js/preview-pdv.js',previewDir + '/js/preview-cardapio.js',previewDir + '/js/preview-design-review.js',previewDir + '/js/dashboard.js',previewDir + '/js/estoque.js', previewDir + '/js/spa-navigation.js']) {
  execFileSync(process.execPath,['--check',file],{stdio:'inherit'});
}
console.log('PASS: preview isolado, navegação, fontes canônicas e JS');
