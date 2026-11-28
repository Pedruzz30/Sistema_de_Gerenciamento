import { mkdtempSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, dirname, join, resolve } from 'node:path';

const key = 'STOCKOS_PREVIEW_WORKSPACE';

// A saída padrão continua sendo a da Netlify; testes usam diretórios temporários próprios.
export function previewOutput(env = process.env) {
  if (!env[key]) return resolve('dist-preview');
  const workspace = resolve(env[key]);
  if (dirname(workspace) !== resolve(tmpdir()) ||
      !/^stockos-preview-[A-Za-z0-9]{6}$/.test(basename(workspace)) ||
      !statSync(workspace).isDirectory()) {
    throw new Error('Workspace temporário de preview inválido.');
  }
  return join(workspace, 'dist-preview');
}

// Cada processo de teste possui uma saída que nenhum outro build ou servidor usa.
export function isolatePreviewTest() {
  const workspace = mkdtempSync(join(tmpdir(), 'stockos-preview-'));
  process.env[key] = workspace;
  process.once('exit', () => {
    try { rmSync(workspace, {recursive:true, force:true}); }
    catch (error) { console.warn('Não foi possível limpar o preview de teste:', error.message); }
  });
  return previewOutput();
}
