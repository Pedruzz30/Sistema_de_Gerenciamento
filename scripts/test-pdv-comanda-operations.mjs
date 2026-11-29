import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
const storageApi=(map)=>({get length(){return map.size;},key:i=>[...map.keys()][i]??null,getItem:k=>map.get(k)||null,setItem:(k,v)=>map.set(k,v),removeItem:k=>map.delete(k)});
const js=await readFile('src/main/resources/static/js/pdv.js','utf8');
const html=await readFile('src/main/resources/static/caixas.html','utf8');
new vm.Script(js);
const get=n=>{const start=js.indexOf('function '+n+'(');return js.slice(start,js.indexOf('\n}',start)+2);};
const q=new Function(get('quantidadeComandaPDV')+'\nreturn quantidadeComandaPDV;')();
for(const [s,max,want] of [['',2,0],['1,5',2,1.5],['0.000001',2,.000001],['2',2,2],['2.1',2,NaN],['-1',2,NaN],['1e-3',2,NaN],['0.0000001',2,NaN],['Infinity',2,NaN]])assert.ok(Object.is(q(s,max),want),s);
const parcela=new Function(get('validarParcelaDivisaoPDV')+'\nreturn validarParcelaDivisaoPDV;')();
assert.equal(parcela(null,1,10),null);
assert.equal(parcela({modo:'iguais'},10,10),null);
assert.ok(parcela({modo:'iguais'},5,10));
assert.ok(parcela({modo:'itens'},5,5));
assert.equal(parcela({modo:'itens',pendente:{1:2}},5,5),null);
assert.ok(parcela({modo:'itens',pendente:{1:2}},2,5));
const parte=new Function(js.slice(js.indexOf('function parteIgualPDV('),js.indexOf('function quantidadeRestanteDivisaoPDV('))+'\nreturn parteIgualPDV;')();
assert.equal(parte(10.03,3),3.34);assert.equal(parte(.01,2),0);
const restante=new Function(js.slice(js.indexOf('function quantidadeRestanteDivisaoPDV('),js.indexOf('function valorSugeridoPDV('))+'\nreturn quantidadeRestanteDivisaoPDV;')();
assert.equal(restante(.123456,.123455),.000001);
const recusa=new Function(get('recusaClaraComandaPDV')+'\nreturn recusaClaraComandaPDV;')();
for(const status of [408,409,425,429,500,503])assert.equal(recusa(status),false);
assert.equal(recusa(400),true);assert.equal(recusa(403),true);
for(const tipo of ['transferir','retirar'])assert.equal(html.split('id="pdv-'+tipo+'-resumo"').length,2);
const fields=[{value:'1',dataset:{transferirItem:'1',maximo:'2'}}];
const read=new Function('document','pdvCarrinho',get('quantidadeComandaPDV')+'\n'+get('lerSelecaoComandaPDV')+'\nreturn lerSelecaoComandaPDV;')({querySelectorAll:()=>fields},[{id:1,quantidade:2}]);
assert.deepEqual(read('transferir'),{itens:[{itemId:1,quantidade:1,quantidadeEsperada:2,inteiro:false}],erro:null});
fields.push({...fields[0]});assert.ok(read('transferir').erro);
fields.length=1;fields[0].dataset.maximo='3';assert.ok(read('transferir').erro);
assert.match(js,/estadoMutacaoComandaPDV\('transferir','enviando'\)/);
assert.match(js,/estadoMutacaoComandaPDV\('retirar','enviando'\)/);
assert.match(js,/await recarregarOrigemComandaPDV\(vendaOrigemId\)/);
console.log('PASS comandas: seleção, precisão, parcelas, respostas incertas e contratos.');

async function testarMutacao(tipo) {
  const campos=[{value:'1',dataset:{[tipo+'Item']:'11',maximo:'2'}}],requests=[],alerts=[];
  let aberta=true,resolve, strategy=()=>new Promise(r=>{resolve=r;});
  const camposModal={inert:false},botao={disabled:false},nodes={
    ['modal-pdv-'+tipo]:{querySelector:()=>camposModal,querySelectorAll:()=>[botao],classList:{contains:()=>aberta}},
    'pdv-transferir-destino':{value:'12'},
    'pdv-retirar-motivo':{value:'Lançado errado'},
    'pdv-retirar-autorizacao':{hidden:true},
    'pdv-retirar-gerente-senha':{value:'senha'}
  };
  const storage=new Map();
  const env={usuario:{ru:7},window:{localStorage:storageApi(storage),sessionStorage:storageApi(new Map())},
    document:{getElementById:id=>nodes[id]||botao,querySelectorAll:()=>campos},
    fetch:async(...a)=>{if(a[0]==='/api/comandas/12/identidade')return {ok:true,json:async()=>({numero:12,vendaId:92})};requests.push(a);return strategy(...a);},
    mostrarAlert:(...a)=>alerts.push(a),limparAlert(){},setLoading:(b,v)=>b.disabled=v,
    fecharModal(){aberta=false;},focarLeituraPDV(){},renderCarrinho(){},renderCardapio(){},atualizarComandaPDV(){},
    safeReadErrorMessage:async()=> 'Recusa',numeroComandaPDV:()=>null,formatarMoedaPDV:String};
  const code=[
    "let pdvNumeroCaixa=1,pdvFinalizando=false,pdvLimpandoCarrinho=false,pdvTentativaFinalizacao=null,pdvComandaMutacao=null,pdvComandaAtual={numero:7},pdvVendaAtual={id:91,itens:[{id:11,quantidade:2,status:'ATIVO'}]},pdvCarrinho=pdvVendaAtual.itens,pdvDraftPayloadPorItemVenda={};",
    "function itensAtivosVendaPDV(){return pdvVendaAtual.itens;}",
    ...['chavePendenciaComandaPDV','validarPendenciaComandaPDV','registrarPendenciaComandaPDV','limparPendenciaComandaPDV','lerPendenciaComandaPDV','gerarIdempotencyKeyPDV','quantidadeComandaPDV','lerSelecaoComandaPDV','estadoMutacaoComandaPDV','recusaClaraComandaPDV','avisarMutacaoIncertaPDV','operacaoPendentePDV'].map(get),
    'async '+get('recarregarOrigemComandaPDV'),
    'async '+get(tipo==='transferir'?'confirmarTransferenciaPDV':'confirmarRetiradaPDV'),
    get(tipo==='transferir'?'fecharTransferenciaPDV':'fecharRetiradaPDV'),
    'return {confirm:'+(tipo==='transferir'?'confirmarTransferenciaPDV':'confirmarRetiradaPDV')+',close:'+(tipo==='transferir'?'fecharTransferenciaPDV':'fecharRetiradaPDV')+',state:()=>({venda:pdvVendaAtual,mutacao:pdvComandaMutacao}),reset:()=>{pdvComandaMutacao=null;}};'
  ].join('\n');
  const api=new Function(...Object.keys(env),code)(...Object.values(env));
  const first=api.confirm();
  await api.confirm();
  await Promise.resolve();
  await Promise.resolve();
  api.close();
  assert.equal(requests.length,1);
  assert.match(requests[0][1].headers['Idempotency-Key'],new RegExp('^pdv-'+tipo+'-'));
  assert.equal(JSON.parse(requests[0][1].body).vendaOrigemId,91);
  assert.equal(JSON.parse(requests[0][1].body).itens[0].quantidadeEsperada,2);
  if(tipo==='transferir')assert.equal(JSON.parse(requests[0][1].body).vendaDestinoEsperada,92);
  assert.equal(aberta,true);
  assert.equal(camposModal.inert,true);
  resolve({ok:false,status:503});
  await first;
  assert.equal(api.state().mutacao.estado,'incerta');
  assert.equal(storage.size,1);
  const pendencia=JSON.parse([...storage.values()][0]);
  assert.equal(pendencia.chave,requests[0][1].headers['Idempotency-Key']);
  assert.deepEqual(Object.keys(pendencia).sort(),['chave','numeroOrigem','operadorRu','tipo','vendaOrigemId'].sort());
  assert.equal(botao.disabled,true);
  await api.confirm();
  assert.equal(requests.length,1);
  assert.equal(api.state().venda.id,91);
  assert.ok(alerts.some(a=>String(a[1]).includes('Não repita')));
  api.reset();
  storage.clear(); // Simula recuperacao confirmada; nunca sobrescreve uma tentativa incerta.
  strategy=async(url)=>url==='/api/vendas/91'?{ok:true,json:async()=>({id:91,itens:[{id:11,quantidade:1,status:'ATIVO'}]})}:{ok:true,json:async()=>tipo==='transferir'?({destino:12,vendaDestinoId:92,itensMovidos:1,origemVazia:false}):({numero:7,itensRetirados:1,valor:4.5,comandaFechada:false})};
  await api.confirm();
  assert.equal(requests.length,3);
  assert.notEqual(requests[0][1].headers['Idempotency-Key'],requests[1][1].headers['Idempotency-Key']);
  assert.equal(api.state().venda.itens[0].quantidade,1);
  assert.equal(api.state().mutacao,null);
  assert.equal(storage.size,0);
  assert.equal(camposModal.inert,false);
  assert.equal(aberta,false);
  if(tipo==='retirar')assert.equal(nodes['pdv-retirar-gerente-senha'].value,'');
}
await testarMutacao('transferir');
await testarMutacao('retirar');
console.log('PASS transferências e retiradas: envio único, bloqueio de saída, resposta incerta e reconciliação.');

async function testarRecuperacao(executada, vendaEncerrada, tipo='retirar') {
  const dados={tipo,vendaOrigemId:91,numeroOrigem:7,operadorRu:7,chave:'pdv-'+tipo+'-original'};
  const storage=new Map([['stockos.pdv.pendente.v2.1.'+dados.chave,JSON.stringify(dados)]]);
  const aviso={hidden:true},botao={disabled:false},alerts=[],requests=[];
  const env={usuario:{ru:7},window:{localStorage:storageApi(storage),sessionStorage:storageApi(new Map())},
    document:{getElementById:id=>id==='pdv-recuperar-operacao'?aviso:botao},
    mostrarPainelPDVMobile(){},mostrarAlert:(...a)=>alerts.push(a),atualizarComandaPDV(){},
    renderCarrinho(){},renderCardapio(){},focarLeituraPDV(){},safeReadErrorMessage:async()=> 'Recusa',
    fetch:async(url,opt)=>{requests.push([url,opt]);
      if(url==='/api/comandas/recuperar-operacao'||url==='/api/vendas/91/recuperar-pagamento')return {ok:true,json:async()=>({executada,cancelada:!executada})};
      if(url==='/api/vendas/91')return {ok:true,json:async()=>({id:91,status:vendaEncerrada?'CANCELADA':'RASCUNHO',itens:vendaEncerrada?[]:[{id:11,quantidade:1}]})};
      if(url==='/api/comandas/7/identidade')return {ok:true,json:async()=>({numero:7,vendaId:91,cliente:'Cliente'})};
      throw Error('Rota inesperada '+url);
    }};
  const code=[
    "let pdvNumeroCaixa=1,pdvComandaMutacao=null,pdvComandaAtual=null,pdvVendaAtual=null,pdvCarrinho=[],pdvDraftPayloadPorItemVenda={};",
    ...['chavePendenciaComandaPDV','validarPendenciaComandaPDV','lerPendenciaComandaPDV','limparPendenciaComandaPDV','restaurarMutacaoComandaPDV'].map(get),
    'async '+get('recuperarMutacaoComandaPDV'),
    'return {restaurar:restaurarMutacaoComandaPDV,recuperar:recuperarMutacaoComandaPDV,state:()=>({venda:pdvVendaAtual,comanda:pdvComandaAtual,mutacao:pdvComandaMutacao})};'
  ].join('\n');
  const api=new Function(...Object.keys(env),code)(...Object.values(env));
  api.restaurar();
  assert.equal(api.state().mutacao.estado,'recuperacao');assert.equal(aviso.hidden,false);
  env.usuario.ru=8;
  await api.recuperar();
  assert.equal(requests.length,0);assert.equal(storage.size,1);
  env.usuario.ru=7;
  await api.recuperar();
  assert.equal(requests[0][1].headers['Idempotency-Key'],dados.chave);
  assert.equal(requests[0][0],tipo==='finalizar'?'/api/vendas/91/recuperar-pagamento':'/api/comandas/recuperar-operacao');
  assert.deepEqual(JSON.parse(requests[0][1].body),tipo==='finalizar'?{}:{tipo,vendaOrigemId:91});
  if(tipo==='finalizar'&&!executada)assert.ok(alerts.some(a=>String(a[1]).includes('não estorna')));
  assert.equal(storage.size,0);assert.equal(aviso.hidden,true);assert.equal(api.state().mutacao,null);
  assert.equal(api.state().venda?.id??null,vendaEncerrada?null:91);
  assert.equal(api.state().comanda?.numero??null,vendaEncerrada?null:7);
}
await testarRecuperacao(true,true);
await testarRecuperacao(true,false);
await testarRecuperacao(false,false);
await testarRecuperacao(true,true,'finalizar');
await testarRecuperacao(false,false,'finalizar');
console.log('PASS recuperação após recarga: identidade, operador original, cancelamento seguro e comanda encerrada.');

async function testarReservaEntreAbas() {
  const local=new Map(), sessionA=new Map(), sessionB=new Map();
  let fila=Promise.resolve();
  const locks={request:(nome,fn)=>{const trabalho=fila.then(fn);fila=trabalho.catch(()=>{});return trabalho;}};
  const criarAba=(sessao)=>new Function('window','usuario',[
    "let pdvNumeroCaixa=3;",
    ...['chavePendenciaComandaPDV','validarPendenciaComandaPDV','lerPendenciaComandaPDV','registrarPendenciaComandaPDV','limparPendenciaComandaPDV','gerarIdempotencyKeyPDV'].map(get),
    'return {registrar:registrarPendenciaComandaPDV,ler:lerPendenciaComandaPDV,limpar:limparPendenciaComandaPDV};'
  ].join('\n'))({localStorage:storageApi(local),sessionStorage:storageApi(sessao),navigator:{locks}},{ru:7});
  const abaA=criarAba(sessionA),abaB=criarAba(sessionB);
  const tentativas=await Promise.allSettled([abaA.registrar('finalizar',91,7),abaB.registrar('retirar',92,8)]);
  assert.equal(tentativas.filter(x=>x.status==='fulfilled').length,1);
  assert.equal(local.size,1);
  const chave=tentativas.find(x=>x.status==='fulfilled').value;
  assert.equal(abaB.ler().chave,chave);
  abaB.limpar('chave-incorreta');
  assert.equal(abaA.ler().chave,chave);
  abaB.limpar(chave);assert.equal(abaA.ler(),null);
  const antiga={tipo:'transferir',vendaOrigemId:93,numeroOrigem:9,operadorRu:7,chave:'legado'};
  sessionA.set('stockos.pdv.comanda-pendente.v1.3',JSON.stringify(antiga));
  assert.deepEqual(abaA.ler(),antiga);assert.equal(sessionA.size,0);
  assert.deepEqual(abaB.ler(),antiga);abaB.limpar(antiga.chave);assert.equal(local.size,0);
}
await testarReservaEntreAbas();
console.log('PASS persistência entre abas: reserva serializada, remoção por chave e migração da sessão.');
