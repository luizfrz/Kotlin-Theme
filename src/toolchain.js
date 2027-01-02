'use strict';
// Localiza o JDK e o compilador Kotlin. Não depende do PATH estar completo:
// VS Code aberto pelo menu (ou em Flatpak/Snap) costuma não herdar o PATH do terminal.

const fs = require('fs');
const os = require('os');
const path = require('path');

const MIN_JAVA = 17;
const exe = process.platform === 'win32' ? '.exe' : '';

function children(dir) {
  try {
    return fs.readdirSync(dir).sort().reverse().map((name) => path.join(dir, name));
  } catch {
    return [];
  }
}

/** Pastas-raiz (pai de "bin") de um executável encontrado no PATH, seguindo links. */
function fromPath(names, env) {
  const result = [];
  for (const dir of (env.PATH || env.Path || '').split(path.delimiter).filter(Boolean)) {
    for (const name of names) {
      try {
        result.push(path.dirname(path.dirname(fs.realpathSync(path.join(dir, name)))));
      } catch {
        // não está nesta pasta
      }
    }
  }
  return result;
}

function expandHome(p) {
  return p && p.startsWith('~') ? path.join(os.homedir(), p.slice(1)) : p;
}

function javaVersion(home) {
  try {
    const release = fs.readFileSync(path.join(home, 'release'), 'utf8');
    const match = /JAVA_VERSION="(?:1\.)?(\d+)/.exec(release);
    return match ? Number(match[1]) : 0;
  } catch {
    return 0;
  }
}

/** Um JDK completo (com jdb, portanto com a JDI) na versão mínima. */
function isJdk(home) {
  return fs.existsSync(path.join(home, 'bin', 'jdb' + exe)) && javaVersion(home) >= MIN_JAVA;
}

function isKotlin(home) {
  return fs.existsSync(path.join(home, 'lib', 'kotlin-compiler.jar'));
}

function jdkCandidates(env) {
  const home = os.homedir();
  const programs = [env.ProgramFiles, env.LOCALAPPDATA && path.join(env.LOCALAPPDATA, 'Programs')].filter(Boolean);
  return [
    env.JAVA_HOME,
    ...fromPath(['javac' + exe], env),
    path.join(home, '.sdkman/candidates/java/current'),
    ...[
      '/usr/lib/jvm', '/usr/lib64/jvm', '/opt', path.join(home, '.local/opt'), path.join(home, '.jdks'),
      path.join(home, '.gradle/jdks'), path.join(home, '.sdkman/candidates/java'),
      ...programs.flatMap((p) => ['Java', 'Eclipse Adoptium', 'Microsoft', 'Zulu'].map((v) => path.join(p, v))),
    ].flatMap(children),
    ...children('/Library/Java/JavaVirtualMachines').map((p) => path.join(p, 'Contents/Home')),
    '/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home',
    '/usr/local/opt/openjdk/libexec/openjdk.jdk/Contents/Home',
  ].filter(Boolean);
}

function kotlinCandidates(env) {
  const home = os.homedir();
  return [
    env.KOTLIN_HOME,
    ...fromPath(['kotlinc', 'kotlinc.bat'], env),
    path.join(home, '.sdkman/candidates/kotlin/current'),
    path.join(home, '.local/opt/kotlinc'),
    path.join(home, 'kotlinc'),
    '/opt/kotlinc', '/opt/kotlin', '/usr/share/kotlin', '/usr/share/kotlinc', '/usr/lib/kotlin',
    '/snap/kotlin/current',
    '/opt/homebrew/opt/kotlin/libexec', '/usr/local/opt/kotlin/libexec',
    'C:\\kotlinc',
    env.ProgramFiles && path.join(env.ProgramFiles, 'kotlinc'),
  ].filter(Boolean);
}

/** Uma configuração explícita nunca é trocada em silêncio por outra instalação. */
function resolve(configured, candidates, valid) {
  if (configured) {
    const home = expandHome(configured);
    return valid(home) ? home : undefined;
  }
  return candidates.find(valid);
}

function findJdk(configured, env = process.env) {
  return resolve(configured, jdkCandidates(env), isJdk);
}

function findKotlin(configured, env = process.env) {
  return resolve(configured, kotlinCandidates(env), isKotlin);
}

function javaExecutable(jdkHome) {
  return path.join(jdkHome, 'bin', 'java' + exe);
}

module.exports = { MIN_JAVA, expandHome, findJdk, findKotlin, javaExecutable, javaVersion };
