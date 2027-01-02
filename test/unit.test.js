'use strict';
const assert = require('node:assert');
const path = require('node:path');
const test = require('node:test');
const { parseDiagnostics } = require('../src/compiler');
const { fileClass, findMain, sourceRoot, sourcesFor } = require('../src/sources');
const { findJdk, findKotlin } = require('../src/toolchain');

const example = path.join(__dirname, '../exemplo');

test('nome da classe gerada para o arquivo', () => {
  assert.equal(fileClass('/a/main.kt', ''), 'MainKt');
  assert.equal(fileClass('/a/meu-app.kt', ''), 'Meu_appKt');
  assert.equal(fileClass('/a/1a.kt', ''), '_1aKt');
  assert.equal(fileClass('/a/x.kt', '@file:JvmName("App")\n'), 'App');
});

test('localiza o main', () => {
  assert.equal(findMain('/a/App.kt', 'package a.b\nfun main() {}').mainClass, 'a.b.AppKt');
  assert.equal(findMain('/a/App.kt', 'suspend fun main(args: Array<String>) {}').mainClass, 'AppKt');
  assert.equal(findMain('/a/App.kt', 'object Inicio {\n @JvmStatic fun main(a: Array<String>) {}\n}').mainClass, 'Inicio');
  assert.equal(findMain('/a/App.kt', 'class A { fun main() {} }'), undefined);
  assert.equal(findMain('/a/App.kt', '// fun main() {}\nval s = "fun main()"'), undefined);
  assert.equal(findMain('/a/App.kt', 'val s = "{"\nfun main() {}').mainClass, 'AppKt');
});

test('escopo de compilação', () => {
  const main = path.join(example, 'src/Main.kt');
  assert.deepEqual(sourcesFor(main, example, 'auto').map((f) => path.basename(f)), ['Loja.kt', 'Main.kt']);
  assert.deepEqual(sourcesFor(main, example, 'file'), [main]);
  assert.equal(sourceRoot('/w/app/src/main/kotlin/a/B.kt', '/w'), path.normalize('/w/app/src/main/kotlin'));
  assert.equal(sourceRoot('/w/B.kt', '/w'), undefined);
});

test('converte a saída do kotlinc em diagnósticos', () => {
  const text = "warning: aviso geral\nsrc/a.kt:5:18: error: type mismatch.\nlinha extra\n    val s: Int = \"a\"\n                 ^^^\nsrc/a.kt:7:5: warning: outro.\n";
  assert.deepEqual(parseDiagnostics(text, '/w'), [
    { file: path.resolve('/w/src/a.kt'), line: 5, column: 18, length: 3, severity: 'error', message: 'type mismatch.\nlinha extra' },
    { file: path.resolve('/w/src/a.kt'), line: 7, column: 5, length: 1, severity: 'warning', message: 'outro.' },
  ]);
});

test('configuração inválida não cai na detecção automática', () => {
  assert.equal(findJdk('/nao/existe'), undefined);
  assert.equal(findKotlin('/nao/existe'), undefined);
});
