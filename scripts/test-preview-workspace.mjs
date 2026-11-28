import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdtemp, mkdir, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { previewOutput } from './preview-workspace.mjs';

const run = promisify(execFile);
const builder = resolve('scripts/build-preview.mjs');
const workspaces = [];
async function workspace() {
  const dir = await mkdtemp(join(tmpdir(), 'stockos-preview-'));
  workspaces.push(dir);
  const env = {...process.env, STOCKOS_PREVIEW_WORKSPACE:dir};
  return {dir, env, out:previewOutput(env)};
}
const build = (ws, cwd=process.cwd()) => run(process.execPath,[builder],{cwd,env:ws.env});
try {
  const [a,b] = await Promise.all([workspace(),workspace()]);
  assert.notEqual(a.out,b.out);
  await Promise.all([build(a),build(b)]);
  const file = 'dashboard.html';
  const before = await readFile(join(a.out,file),'utf8');
  assert.match(before,/preview-mock\.js/);
  assert.equal(await readFile(join(b.out,file),'utf8'),before);
  // Uma montagem que falha antes da publicação preserva o artefato válido.
  await assert.rejects(build(a,a.dir));
  assert.equal(await readFile(join(a.out,file),'utf8'),before);
  // Outro build não pode destruir a saída enquanto o lock estiver ocupado.
  await mkdir(a.out+'.lock');
  await assert.rejects(build(a),/build de preview ativo/);
  assert.equal(await readFile(join(a.out,file),'utf8'),before);
  await rm(a.out+'.lock',{recursive:true});
  await build(a);
  assert.equal(await readFile(join(b.out,file),'utf8'),before);
  assert.throws(()=>previewOutput({...process.env,STOCKOS_PREVIEW_WORKSPACE:process.cwd()}),/inválido/);
  console.log('PASS preview: concurrent isolated builds, lock, failed build preserves previous output.');
} finally {
  await Promise.all(workspaces.map(dir=>rm(dir,{recursive:true,force:true})));
}
