import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';

execFileSync(process.execPath,['scripts/build-preview.mjs'],{stdio:'inherit'});
const pages = {
  'login.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'dashboard.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'estoque.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'fornecedores.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'notas.html': ['preview-scale','preview-beverages','preview-mock','preview-notes','preview-design-review'],
  'caixas.html': ['preview-scale','preview-beverages','preview-mock','preview-pdv','preview-design-review'],
  'cotacoes.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'funcionarios.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'logs.html': ['preview-scale','preview-beverages','preview-mock','preview-design-review'],
  'cardapio.html': ['preview-scale','preview-beverages','preview-mock','preview-cardapio','preview-design-review']
};
for (const [page, expected] of Object.entries(pages)) {
  const html = await readFile('dist-preview/'+page,'utf8');
  // Management pages share the complete POS adapter to avoid a document
  // reload when visiting Comandas; login does not need the adapter.
  const required = page === 'login.html' ? expected : [
    ...expected.slice(0,3), 'preview-caixa-completo', ...expected.slice(3)
  ];
  const actual = [...html.matchAll(/<script src="\/js\/(preview-[\w-]+)\.js"><\/script>/g)].map(m=>m[1]);
  assert.deepEqual(actual,required,page+' should only load its preview mocks and shared navigation adapter');
  assert.doesNotMatch(html,/<link rel="stylesheet" href="\/css\/[a-z-]+-refinement\.css">/,'Preview refinements load through the design toggle');
  assert.match(html,/<link rel="stylesheet" href="app.css">/,'Canonical styles remain');
}
const page = await readFile('dist-preview/dashboard.html','utf8');
assert.doesNotMatch(page,/chart\.umd\.min\.js/,'Chart.js is lazy');
const dashboard = await readFile('dist-preview/js/dashboard.js','utf8');
assert.match(dashboard,/carregarChartJsSobDemanda/);
assert.match(dashboard,/carregarRentabilidadeSobDemanda/);
const css = await readFile('dist-preview/css/stockos-design.bundle.css','utf8');
assert.equal((css.match(/@import/g)||[]).length,1);
assert.ok(css.length>150000,'CSS bundle is unexpectedly empty');
console.log('PASS performance: selective demo scripts, single CSS bundle, no duplicated refinements, lazy charts');