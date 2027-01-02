'use strict';
// Chama o kotlinc oficial direto pela JVM, sem passar pelos scripts kotlinc/kotlinc.bat.

const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');
const { expandHome, javaExecutable, javaVersion } = require('./toolchain');

const CLASSES_DIR = 'kotlinc-classes';

/** Argumentos de "java" para rodar o compilador (mesma chamada do script kotlinc). */
function compilerCommand(tools, args) {
  const lib = path.join(tools.kotlin, 'lib');
  const jvm = ['-Xmx1g', '-Dkotlin.colors.enabled=false', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8'];
  if (javaVersion(tools.jdk) >= 24) jvm.push('--enable-native-access=ALL-UNNAMED', '--sun-misc-unsafe-memory-access=allow');
  return [
    ...jvm,
    '-cp', path.join(lib, 'kotlin-preloader.jar'),
    'org.jetbrains.kotlin.preloading.Preloader',
    '-cp', path.join(lib, 'kotlin-compiler.jar'),
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-kotlin-home', tools.kotlin,
    ...args,
  ];
}

/** Resolve caminhos relativos e expande "pasta/*.jar". */
function expandClasspath(entries, base) {
  return entries.flatMap((entry) => {
    const full = path.resolve(base, expandHome(entry));
    if (!/^\*(\.jar)?$/.test(path.basename(full))) return [full];
    const dir = path.dirname(full);
    try {
      return fs.readdirSync(dir).filter((name) => name.endsWith('.jar')).sort().map((name) => path.join(dir, name));
    } catch {
      return [];
    }
  });
}

/** Converte a saída do kotlinc em [{ file, line, column, length, severity, message }]. */
function parseDiagnostics(output, cwd) {
  const result = [];
  let current;
  for (const line of output.split(/\r?\n/)) {
    const header = /^(.+?\.kts?):(\d+):(\d+): (error|warning|info): (.*)$/.exec(line);
    if (header) {
      current = {
        file: path.resolve(cwd, header[1]), line: Number(header[2]), column: Number(header[3]),
        length: 1, severity: header[4], message: header[5], extra: [],
      };
      result.push(current);
    } else if (/^(error|warning|info|exception|logging): /.test(line)) {
      current = undefined;
    } else if (current) {
      const caret = /^\s*(\^+)\s*$/.exec(line);
      if (caret) {
        current.length = caret[1].length;
        current.extra.pop(); // linha de código que o kotlinc repete acima do ^
        finish(current);
        current = undefined;
      } else {
        current.extra.push(line);
      }
    }
  }
  return result.map(({ extra, ...diagnostic }) => diagnostic);
}

function finish(diagnostic) {
  if (diagnostic.extra.length) diagnostic.message += '\n' + diagnostic.extra.join('\n');
}

/**
 * Compila para <outputDir>/kotlinc-classes, ou para um .jar executável se "jar" for informado.
 * options: { tools, sources, classpath, args, cwd, outputDir, jar, onOutput, signal }
 */
function compile(options) {
  const classes = path.join(options.outputDir, CLASSES_DIR);
  const target = options.jar || classes;
  // Sem isto, classes de arquivos apagados continuariam valendo.
  if (!options.jar) fs.rmSync(classes, { recursive: true, force: true });
  fs.mkdirSync(path.dirname(target), { recursive: true });

  const args = ['-d', target];
  if (options.jar) args.push('-include-runtime');
  if (options.classpath.length) args.push('-classpath', options.classpath.join(path.delimiter));
  args.push(...options.args, ...options.sources);

  return new Promise((resolve, reject) => {
    const child = spawn(javaExecutable(options.tools.jdk), compilerCommand(options.tools, args), {
      cwd: options.cwd, signal: options.signal, stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    for (const stream of [child.stdout, child.stderr]) {
      stream.setEncoding('utf8');
      stream.on('data', (text) => {
        output += text;
        if (options.onOutput) options.onOutput(text);
      });
    }
    child.on('error', reject);
    child.on('close', (code) => resolve({
      ok: code === 0, code, output, target, diagnostics: parseDiagnostics(output, options.cwd),
    }));
  });
}

function runtimeClasspath(tools, classes, classpath) {
  const lib = path.join(tools.kotlin, 'lib');
  return [classes, ...classpath, path.join(lib, 'kotlin-stdlib.jar'), path.join(lib, 'kotlin-reflect.jar')];
}

module.exports = { CLASSES_DIR, compile, compilerCommand, expandClasspath, parseDiagnostics, runtimeClasspath };
