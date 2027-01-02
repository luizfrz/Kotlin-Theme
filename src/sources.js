'use strict';
// Leitura leve de fontes Kotlin: onde estão, qual o pacote e onde está o main.

const fs = require('fs');
const path = require('path');

const IGNORED = new Set(['build', 'out', 'bin', 'dist', 'target', 'node_modules', 'test', 'androidTest']);

/** Troca comentários e strings por espaços, mantendo as posições. */
function blankOut(text) {
  return text.replace(
    /\/\*[\s\S]*?\*\/|\/\/[^\n]*|"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])+'/g,
    (match) => match.replace(/[^\n]/g, ' ')
  );
}

/** Classe que o kotlinc gera para as funções de topo do arquivo. */
function fileClass(file, text) {
  const custom = /@file:\s*(?:\[\s*)?JvmName\s*\(\s*"([^"]+)"\s*\)/.exec(text);
  if (custom) return custom[1];
  let name = path.basename(file, path.extname(file)).replace(/[^\p{L}\p{N}_$]/gu, '_');
  if (/^\p{N}/u.test(name)) name = '_' + name;
  return name[0].toUpperCase() + name.slice(1) + 'Kt';
}

/** { mainClass, offset } do "fun main" de topo ou de um "@JvmStatic fun main" em object. */
function findMain(file, text) {
  const code = blankOut(text);
  const pkg = /^\s*package\s+([\w.`]+)/m.exec(code);
  const prefix = pkg ? pkg[1].replace(/`/g, '') + '.' : '';
  const pattern = /(@JvmStatic\s+)?(?:public\s+|suspend\s+)*\bfun\s+main\s*\(/g;
  for (let match; (match = pattern.exec(code)); ) {
    const before = code.slice(0, match.index);
    const depth = before.split('{').length - before.split('}').length;
    const offset = match.index + match[0].lastIndexOf('fun');
    if (depth === 0) return { mainClass: prefix + fileClass(file, text), offset };
    if (depth === 1 && match[1]) {
      const owners = [...before.matchAll(/\bobject\s+(\w+)/g)];
      if (owners.length) return { mainClass: prefix + owners[owners.length - 1][1], offset };
    }
  }
  return undefined;
}

function listKotlin(root) {
  const result = [];
  const visit = (dir) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) {
        if (!entry.name.startsWith('.') && !IGNORED.has(entry.name)) visit(full);
      } else if (entry.name.endsWith('.kt')) {
        result.push(full);
      }
    }
  };
  visit(root);
  return result.sort();
}

/** Raiz de fontes que contém o arquivo ("src/main/kotlin" ou "src"), ou undefined se for avulso. */
function sourceRoot(file, workspace) {
  if (!workspace) return undefined;
  const relative = path.relative(workspace, path.dirname(file));
  if (relative.startsWith('..') || path.isAbsolute(relative)) return undefined;
  const parts = relative.split(path.sep);
  const src = parts.indexOf('src');
  if (src < 0) return undefined;
  const standard = parts[src + 1] === 'main' && parts[src + 2] === 'kotlin';
  return path.join(workspace, ...parts.slice(0, src + (standard ? 3 : 1)));
}

/** Arquivos a compilar junto com "file", conforme o escopo (auto, file ou project). */
function sourcesFor(file, workspace, scope) {
  if (scope === 'file') return [file];
  const root = sourceRoot(file, workspace) || (scope === 'project' ? workspace || path.dirname(file) : undefined);
  if (!root) return [file];
  const all = listKotlin(root);
  return all.includes(file) ? all : [...all, file];
}

module.exports = { blankOut, fileClass, findMain, listKotlin, sourceRoot, sourcesFor };
