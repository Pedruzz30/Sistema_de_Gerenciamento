import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
const html=await readFile('src/main/resources/static/caixas.html','utf8');
const storageApi=(map)=>({get length(){return map.size;},key:i=>[...map.keys()][i]??null,getItem:k=>map.get(k)||null,setItem:(k,v)=>map.set(k,v),removeItem:k=>map.delete(k)});
const js=await readFile('src/main/resources/static/js/pdv.js','utf8');
const css=await readFile('src/main/resources/static/css/caixas-refinement.css','utf8');
new vm.Script(js);
for(const id of ['pdv-pag-edicao','pdv-pag-pendente','pdv-pag-notas','pdv-pag-atalhos-dinheiro','btn-pdv-voltar-itens','pdv-pag-troco-label'])assert.equal(html.split('id="'+id+'"').length,2);
assert.match(css,/\.pdv-work-payment-edit\[inert\]/);
assert.match(js,/body: tentativa\.corpo/);
assert.match(js,/const pagamentosCupom = tentativa\.pagamentosCupom/);
const part=(start,end)=>js.slice(js.indexOf(start),js.indexOf(end,js.indexOf(start)));
const nodes={};
const modal={classList:{contains:()=>true}};
const calls=[];
const doc={getElementById(id){if(id==='modal-pdv')return modal;if(id==='pdv-pagamento')return {hidden:false};return nodes[id]||null;}};
const source=part('function atalhosPDV(event) {',"document.addEventListener('keydown', atalhosPDV)");
const run=new Function('document','PDV_FORMAS','confirmarPagamentoPDV','aplicarDescontoPDV','bloquearAlteracaoPagamentoPDV','selecionarFormaPDV', 'let pdvFinalizando=false,pdvTentativaFinalizacao=null;'+source+'\nreturn {key:atalhosPDV,lock:v=>{pdvTentativaFinalizacao=v;}};')(doc,[{codigo:'PIX',tecla:'F6'}],()=>calls.push('confirmar'),()=>calls.push('desconto'),()=>calls.push('bloqueado'),()=>calls.push('pix'));
function key(target,extra={}){let prevented=false;run.key({key:'Enter',target,preventDefault(){prevented=true;},stopImmediatePropagation(){},...extra});return prevented;}
for(const id of ['pdv-leitura','pdv-busca','pdv-cupom-auto','outro'])assert.equal(key({id,tagName:'INPUT',type:id==='pdv-cupom-auto'?'checkbox':'text',closest:()=>null}),false);
assert.equal(key({id:'btn-pdv-voltar-itens',tagName:'BUTTON',closest:()=>({})}),false);
assert.equal(calls.length,0);
assert.equal(key({id:'pdv-pag-valor',tagName:'INPUT',type:'number',closest:()=>null}),true);
assert.deepEqual(calls,['confirmar']);
assert.equal(key({id:'pdv-pag-recebido',tagName:'INPUT',type:'number',closest:()=>null},{repeat:true}),true);
assert.equal(calls.length,1);
assert.equal(key({id:'pdv-desconto-entrada',tagName:'INPUT',closest:s=>s==='#pdv-desconto-form'?{}:null}),true);
assert.deepEqual(calls,['confirmar','desconto']);
assert.equal(key({id:'pdv-pag-valor',tagName:'INPUT',closest:()=>null},{isComposing:true}),false);
run.lock({chave:'x'});
assert.equal(key({id:'pdv-pag-valor',tagName:'INPUT',closest:()=>null}),true);
assert.equal(key({id:'btn-pdv-confirmar-pagamento',tagName:'BUTTON',closest:()=>({})}),false);
assert.deepEqual(calls,['confirmar','desconto','bloqueado']);
const ler=new Function('document',part('function lerNumeroCampo(id) {','function bloquearAlteracaoPagamentoPDV() {')+'\nreturn lerNumeroCampo;')({getElementById:()=>nodes.campo});
for(const [value,expected] of [['',null],['0',0],['34.50',34.5],['12,30',12.3],['-1',NaN],['1e3',NaN],['1.001',NaN],['Infinity',NaN]]){nodes.campo={value};assert.ok(Object.is(ler('campo'),expected),value);}
nodes.campo={value:'',validity:{badInput:true}};assert.ok(Number.isNaN(ler('campo')));
console.log('PASS pagamento: teclado contextual, proteção pendente, centavos e seletores.');

async function testRetrySnapshot() {
  const requests=[], alerts=[], loading=[];
  let behavior;
  const controls = {};
  for(const id of ['pdv-pagamento','pdv-pag-edicao','pdv-pag-pendente','btn-pdv-voltar-itens','btn-pdv-confirmar-pagamento','pdv-leitura','pdv-shell','pdv-desconto-form','btn-pdv-finalizar','pdv-comanda-label','pdv-work-balcao']){
    controls[id]={hidden:false,disabled:false,focus(){},dataset:{},querySelector(){return null;}};
  }
  const doc={getElementById:id=>controls[id]||null,addEventListener(){},querySelectorAll(){return [];}};
  const injected=js.replace(/\}\)\(\);\s*$/,String.raw`
  window.__paymentTest={
    set(){pdvNumeroCaixa=1;pdvVendaAtual={id:77,status:'ABERTA',itens:[{id:1,status:'ATIVO',quantidade:1,subtotal:34}]};pdvCarrinho=pdvVendaAtual.itens;pdvPagamentos=[{forma:'DINHEIRO',valor:34,valorRecebido:50}];pdvComandaAtual={numero:7};},
    change(){pdvPagamentos=[{forma:'PIX',valor:34,valorRecebido:null}];},
    state(){return {key:pdvTentativaFinalizacao?.chave,body:pdvTentativaFinalizacao?.corpo,sale:pdvVendaAtual,payment:pdvPagamentos};}
  };
  renderCarrinho=()=>{};
  renderCardapio=()=>{};
  recarregarDisponibilidadePDV=async()=>{};
  dadosCupomPDV=()=>({});
  cupomAutomaticoPDV=()=>false;
  acrescentarBotaoAlertaPDV=()=>{};
  atualizarComandaPDV=()=>{};
  mostrarPainelPDVMobile=()=>{};
})();`);
  const storage=new Map();
  const window={StockOSPages:{},localStorage:storageApi(storage),sessionStorage:storageApi(new Map())};
  const env={window,usuario:{ru:7},document:doc,location:{pathname:'/caixas.html'},
    fetch:async(url,opt)=>{requests.push({url,opt});return behavior();},
    mostrarAlert:(...a)=>alerts.push(a),limparAlert(){},setLoading:(b,v)=>loading.push(v),
    showToast(){},carregarCaixas(){},console:{warn(){}},setTimeout:f=>f(),clearTimeout(){},fecharModal(){},safeReadErrorMessage:async()=> 'Conflito'};
  new Function(...Object.keys(env),injected)(...Object.values(env));
  const api=window.__paymentTest;
  const conflito = codigo=>({ok:false,status:409,clone:()=>({json:async()=>({codigo})})});
  for(const codigo of ['PRECO_VARIACAO_ALTERADO','FICHA_PUBLICADA_ALTERADA']){
    api.set();
    behavior=async()=>conflito(codigo);
    await window.finalizarVendaPDV();
    assert.equal(api.state().key,undefined,codigo);
    assert.equal(storage.size,0,codigo);
    assert.equal(controls['btn-pdv-voltar-itens'].disabled,false,codigo);
    assert.equal(api.state().sale.id,77);
  }
  api.set();
  behavior=async()=>conflito('IDEMPOTENCIA_EM_PROCESSAMENTO');
  await window.finalizarVendaPDV();
  assert.ok(api.state().key);
  assert.equal(storage.size,1);
  assert.equal(controls['btn-pdv-voltar-itens'].disabled,true);
  behavior=async()=>conflito('PRECO_VARIACAO_ALTERADO');
  await window.confirmarPagamentoPDV();
  assert.ok(api.state().key,'Recusa após resultado incerto não prova que a primeira falhou');
  behavior=async()=>({ok:true,json:async()=>({id:77,status:'FINALIZADA'})});
  await window.confirmarPagamentoPDV();
  assert.equal(storage.size,0);
  requests.length=0;
  api.set();
  controls['pdv-pagamento'].hidden=false; // A nova venda reabre a tela de pagamento.
  behavior=async()=>{throw Error('network');};
  await window.finalizarVendaPDV();
  assert.ok(api.state().key);
  assert.equal(storage.size,1);
  const salvo=JSON.parse([...storage.values()][0]);
  assert.equal(salvo.tipo,'finalizar');assert.equal(salvo.chave,api.state().key);
  assert.deepEqual(Object.keys(salvo).sort(),['tipo','vendaOrigemId','numeroOrigem','operadorRu','chave'].sort());
  assert.equal(controls['pdv-pag-edicao'].inert,true);
  assert.equal(controls['btn-pdv-voltar-itens'].disabled,true);
  assert.equal(controls['pdv-pag-pendente'].hidden,false);
  window.cancelarPagamentoPDV();
  window.fecharPDV();
  window.guardarComandaPDV();
  assert.equal(api.state().sale.id,77);
  assert.equal(api.state().payment[0].forma,'DINHEIRO');
  assert.equal(requests.length,1);
  api.change(); // Simulate corruption of mutable local state: network body must stay immutable.
  behavior=async()=>({ok:false,status:409});
  await window.confirmarPagamentoPDV();
  assert.equal(api.state().sale.id,77);
  assert.equal(requests[1].opt.body,requests[0].opt.body);
  assert.equal(requests[1].opt.headers['Idempotency-Key'],requests[0].opt.headers['Idempotency-Key']);
  behavior=async()=>({ok:true,json:async()=>({id:999,status:'FINALIZADA'})});
  await window.confirmarPagamentoPDV();
  assert.equal(api.state().sale.id,77,'Wrong sale identity must not clear order');
  assert.equal(requests[1].opt.body,requests[0].opt.body);
  assert.equal(requests[1].opt.headers['Idempotency-Key'],requests[0].opt.headers['Idempotency-Key']);
  behavior=async()=>({ok:true,json:async()=>({id:77,status:'FINALIZADA'})});
  await window.confirmarPagamentoPDV();
  assert.equal(api.state().sale,null);
  assert.equal(api.state().key,undefined);
  assert.equal(storage.size,0);
  assert.equal(requests[2].opt.body,requests[0].opt.body);
  assert.equal(requests[3].opt.body,requests[0].opt.body);
  assert.equal(controls['pdv-pag-edicao'].inert,false);
  assert.equal(controls['btn-pdv-voltar-itens'].disabled,false);
  assert.equal(controls['pdv-pag-pendente'].hidden,true);
}
await testRetrySnapshot();
console.log('PASS pagamento: resposta perdida, saída bloqueada, corpo preservado, identidade e confirmação.');
