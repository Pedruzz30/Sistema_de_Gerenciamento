import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
const html=await readFile('src/main/resources/static/caixas.html','utf8');
const js=await readFile('src/main/resources/static/js/pdv.js','utf8');
const css=await readFile('src/main/resources/static/css/caixas-refinement.css','utf8');
new vm.Script(js);
for(const id of ['pdv-shell','pdv-leitura','pdv-busca','pdv-teclas','pdv-categorias','pdv-produtos-grid','pdv-carrinho-itens','pdv-carrinho-qtd','pdv-total','pdv-subtotal','pdv-pagamento','btn-pdv-finalizar','btn-pdv-confirmar-pagamento','pdv-pag-recebido','pdv-work-balcao','pdv-work-desconto','pdv-work-variacao','alert-pdv']) assert.equal(html.split('id="'+id+'"').length,2,id);
for(const acao of ['comandas','vendas','cupom','desconto']) assert.ok(html.includes("acionarAtalhoVisualPDV('"+acao+"')"));
assert.match(js,/aria-pressed="\$\{ativo\}"/);
assert.match(js,/escapeHtml\(entry\.item\)/);
assert.match(js,/escapeHtml\(entry\.variacao\)/);
assert.match(css,/#pdv-shell \[hidden\] \{display:none!important;\}/);
assert.match(css,/\.pdv-teclas \{display:flex;flex-wrap:nowrap;overflow-x:auto/);
assert.match(css,/\.pdv-work-line-amount/);
assert.match(css,/@media\(max-width:640px\)/);
const fn=js.slice(js.indexOf('function acionarAtalhoVisualPDV('),js.indexOf('function atalhosPDV('));
let calls=[],open=true,payment={hidden:true},cart=[];
const doc={getElementById:id=>id==='modal-pdv'?{classList:{contains:()=>open}}:payment};
const scope={document:doc,pdvCarrinho:cart,abrirComandasPDV:()=>calls.push('comandas'),abrirVendasPDV:()=>calls.push('vendas'),imprimirConferenciaOuUltimoCupomPDV:()=>calls.push('cupom'),abrirPagamentoPDV:()=>{calls.push('pagamento');payment.hidden=false;},abrirDescontoPDV:()=>calls.push('desconto'),setTimeout:f=>f()};
const go=new Function(...Object.keys(scope),fn+'\nreturn acionarAtalhoVisualPDV;')(...Object.values(scope));
for(const a of ['comandas','vendas','cupom','inexistente','desconto'])go(a);
assert.deepEqual(calls,['comandas','vendas','cupom']);
cart.push({});
go('desconto');
assert.deepEqual(calls,['comandas','vendas','cupom','pagamento','desconto']);
go('vendas');
assert.equal(calls.length,5);
payment.hidden=true;open=false;go('comandas');
assert.equal(calls.length,5);
console.log('PASS PDV workspace: selectors, visual dispatch, payment guard and mobile layout');

const buscaFonte=js.slice(js.indexOf('function normalizarBuscaCardapioPDV('),js.indexOf('function limparBuscaCardapioPDV('));
const fixture=[
  {id:1,nome:'Água mineral 500ml',categoriaCodigo:'bebidas',categoriaNomeExibicao:'Bebidas',codigo:'AG-500'},
  {id:2,nome:'Água mineral 1500ml',categoriaCodigo:'bebidas',categoriaNomeExibicao:'Bebidas'},
  {id:3,nome:'Porção de batata frita',categoriaCodigo:'porcoes',categoriaNomeExibicao:'Porções'},
  {id:4,nome:'Gelo 5kg',categoriaCodigo:'gelo',categoriaNomeExibicao:'Gelo'},
  {id:5,nome:'Copo de gelo',categoriaCodigo:'gelo',categoriaNomeExibicao:'Gelo'}
];
const search=new Function('pdvItens','pdvBuscaCodigos','document', 'let pdvCategoriaAtiva="todos"; let pdvBuscaVariacoes=new Map();'+buscaFonte+
  '\npdvBuscaVariacoes=agruparVariacoesBuscaPDV([{itemCardapioId:1,variacaoNome:"Gelada"}]);return {query:(q)=>resultadosBuscaPDV(q).map(x=>x.id),categoria:c=>{pdvCategoriaAtiva=c;},filtered:q=>itensFiltradosPDV(resultadosBuscaPDV(q)).map(x=>x.id)};')
  (fixture,new Map([[1,new Set(['7891000100806'])]]),{});
for(const [q,ids] of [
  ['agua',[1,2]],['ÁGUA',[1,2]],['   agua   mineral ',[1,2]],['500 ml agua',[1]],['agua 500ml',[1]],
  ['1500',[2]],['porcao batata',[3]],['batata porções',[3]],['5 kg gelo',[4]],['gelada agua',[1]],
  ['7891000100806',[1]],['AG500',[1]],['gelo',[4,5]],['não existe',[]],['agua batata',[]],['',[1,2,3,4,5]]
])assert.deepEqual(search.query(q),ids,q);
search.categoria('gelo');
assert.deepEqual(search.filtered('agua'),[]);
assert.deepEqual(search.query('agua'),[1,2]);
assert.deepEqual(search.filtered('gelo'),[4,5]);
console.log('PASS PDV search: acentos, caixa, termos, medidas, variações, códigos, ranking e categorias.');
