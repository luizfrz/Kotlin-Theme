'use strict';
// Compila o exemplo de verdade e conversa com o adaptador como o VS Code faria.
const assert = require('node:assert');
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { after, before, describe, test } = require('node:test');
const { compile, runtimeClasspath } = require('../src/compiler');
const { findJdk, findKotlin, javaExecutable } = require('../src/toolchain');

const tools = { jdk: findJdk(), kotlin: findKotlin() };
const skip = tools.jdk && tools.kotlin ? false : 'JDK ou kotlinc não instalado';
const src = path.join(__dirname, '../exemplo/src');
const main = path.join(src, 'Main.kt');
const shop = path.join(src, 'Loja.kt');
let dir;
let build;

class Client {
  constructor() {
    this.seq = 1;
    this.events = [];
    this.seen = [];
    this.waiting = [];
    this.pending = new Map();
    this.child = spawn(javaExecutable(tools.jdk), ['--add-modules', 'jdk.jdi', path.join(__dirname, '../adapter/KotlinDebugAdapter.java')]);
    this.child.stderr.pipe(process.stderr);
    let buffer = Buffer.alloc(0);
    this.child.stdout.on('data', (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      for (;;) {
        const end = buffer.indexOf('\r\n\r\n');
        if (end < 0) return;
        const length = Number(/Content-Length: (\d+)/.exec(buffer.subarray(0, end))[1]);
        if (buffer.length < end + 4 + length) return;
        this.receive(JSON.parse(buffer.subarray(end + 4, end + 4 + length)));
        buffer = buffer.subarray(end + 4 + length);
      }
    });
  }
  receive(message) {
    if (message.type === 'response') return this.pending.get(message.request_seq)(message);
    if (message.type === 'request') {
      const [exe, ...args] = message.arguments.args;
      this.terminal = spawn(exe, args, { cwd: message.arguments.cwd });
      return this.write({ type: 'response', request_seq: message.seq, success: true, command: message.command, body: {} });
    }
    this.events.push(message);
    this.waiting = this.waiting.filter((check) => !check());
  }
  write(message) {
    const body = Buffer.from(JSON.stringify({ seq: this.seq++, ...message }));
    this.child.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
    this.child.stdin.write(body);
  }
  raw(command, args = {}) {
    return new Promise((resolve) => {
      this.pending.set(this.seq, resolve);
      this.write({ type: 'request', command, arguments: args });
    });
  }
  async request(command, args) {
    const response = await this.raw(command, args);
    assert.ok(response.success, `${command}: ${response.message}`);
    return response.body;
  }
  /** Consome o próximo evento com este nome. */
  event(name) {
    return new Promise((resolve) => {
      const check = () => {
        const index = this.events.findIndex((e) => e.event === name);
        if (index < 0) return false;
        resolve(this.events.splice(index, 1)[0].body);
        return true;
      };
      if (!check()) this.waiting.push(check);
    });
  }
  async start(breakpoints, options = {}) {
    await this.request('initialize', { adapterID: 'kotlinc' });
    const { built = build, ...launch } = options;
    const launched = this.request('launch', {
      javaExec: javaExecutable(tools.jdk), classPath: runtimeClasspath(tools, built.target, []), cwd: dir,
      mainClass: 'exemplo.MainKt', sourcePaths: [main, shop], console: 'internalConsole', ...launch,
    });
    await this.event('initialized');
    await launched;
    for (const [file, list] of breakpoints) await this.request('setBreakpoints', { source: { path: file }, breakpoints: list });
    await this.request('setExceptionBreakpoints', { filters: ['uncaught'] });
    await this.request('configurationDone');
  }
  async top(stopped) {
    const { stackFrames } = await this.request('stackTrace', { threadId: stopped.threadId });
    return stackFrames[0];
  }
  async locals(frame) {
    const { scopes } = await this.request('scopes', { frameId: frame.id });
    const ref = scopes[0].variablesReference;
    const { variables } = await this.request('variables', { variablesReference: ref });
    return { ref, byName: Object.fromEntries(variables.map((v) => [v.name, v])) };
  }
  text() {
    return this.seen.join('') + this.events.filter((e) => e.event === 'output').map((e) => e.body.output).join('');
  }
  async end() {
    await this.raw('disconnect', { terminateDebuggee: true });
  }
}

const options = { skip, timeout: 60000 };

// Cada teste usa seu próprio processo, então podem rodar juntos.
describe('compilador e depurador', { concurrency: 3 }, () => {
before(async () => {
  if (skip) return;
  dir = fs.mkdtempSync(path.join(os.tmpdir(), 'kotlin-theme-'));
  build = await compile({ tools, sources: [main, shop], classpath: [], args: [], cwd: dir, outputDir: dir });
  assert.ok(build.ok, build.output);
});

after(() => dir && fs.rmSync(dir, { recursive: true, force: true }));

test('breakpoint, variáveis, expressões, edição e passos', options, async () => {
  const client = new Client();
  await client.start([[main, [{ line: 10, condition: 'nome == "Mouse" && quantidade >= 2' }]]]);
  let stop = await client.event('stopped');
  assert.equal(stop.reason, 'breakpoint');
  let frame = await client.top(stop);
  assert.equal(frame.line, 10);
  assert.equal(frame.source.path, main);
  assert.deepEqual((await client.request('threads')).threads.map((t) => t.name), ['main']);

  const { ref, byName } = await client.locals(frame);
  assert.equal(byName.nome.value, '"Mouse"');
  assert.equal(byName.quantidade.value, '2');
  assert.equal(byName.quantidade.type, 'Int');
  assert.equal(byName.produto.value, 'Produto(nome=Mouse, preco=120.0, quantidade=2)');
  const map = await client.request('variables', { variablesReference: byName.estoque.variablesReference });
  assert.deepEqual(map.variables.map((v) => [v.name, v.value]), [['["Teclado"]', '250.0'], ['["Mouse"]', '120.0'], ['["Cabo"]', '30.0']]);

  const evaluate = async (expression) => (await client.request('evaluate', { expression, frameId: frame.id })).result;
  assert.equal(await evaluate('produto.total * 2 + 1'), '481.0');
  assert.equal(await evaluate('nome.length'), '5');
  assert.equal(await evaluate('estoque["Cabo"] ?: 0'), '30.0');
  assert.equal(await evaluate('estoque.size > 2 || naoExiste()'), 'true');
  assert.equal(await evaluate('"x" + nome.substring(1, 3)'), '"xou"');
  assert.equal((await client.raw('evaluate', { expression: 'sumiu', frameId: frame.id })).success, false);

  assert.equal((await client.request('setVariable', { variablesReference: ref, name: 'quantidade', value: '10' })).value, '10');
  await client.request('next', { threadId: stop.threadId });
  stop = await client.event('stopped');
  assert.equal(stop.reason, 'step');
  assert.equal((await client.top(stop)).line, 11);
  await client.request('next', { threadId: stop.threadId });
  stop = await client.event('stopped');
  frame = await client.top(stop);
  assert.equal(frame.line, 8);
  assert.equal(await evaluate('quantidade'), '11');
  await client.request('continue', { threadId: stop.threadId });
  assert.equal((await client.event('exited')).exitCode, 0);
  await client.event('terminated');
  assert.match(client.text(), /Ana: 3 itens/);
  await client.end();
});

test('entra na função, para dentro de lambda inline e sai', options, async () => {
  const client = new Client();
  await client.start([[main, [{ line: 14 }]], [shop, [{ line: 19, hitCondition: '2' }]]]);
  let stop = await client.event('stopped');
  await client.request('stepIn', { threadId: stop.threadId });
  stop = await client.event('stopped');
  let frame = await client.top(stop);
  assert.equal(frame.name, 'Carrinho.fechar');
  assert.equal(frame.line, 17);
  await client.request('continue', { threadId: stop.threadId });
  stop = await client.event('stopped');
  frame = await client.top(stop);
  assert.equal(frame.line, 19);
  const { byName } = await client.locals(frame);
  assert.equal(byName.soma.value, '250.0');
  assert.match(byName.item.value, /^Produto\(nome=Mouse/);
  assert.ok(!Object.keys(byName).some((name) => name.includes('$')), Object.keys(byName).join());
  await client.request('stepOut', { threadId: stop.threadId });
  stop = await client.event('stopped');
  assert.equal((await client.top(stop)).name, 'MainKt.main');
  await client.end();
});

test('"step over" passa por cima do corpo de forEach', options, async () => {
  const client = new Client();
  await client.start([[shop, [{ line: 18 }]]]);
  let stop = await client.event('stopped');
  await client.request('next', { threadId: stop.threadId });
  stop = await client.event('stopped');
  assert.equal((await client.top(stop)).line, 21);
  await client.end();
});

test('logpoint não para o programa', options, async () => {
  const client = new Client();
  await client.start([[main, [{ line: 10, logMessage: '{nome} custa {preco}' }]]]);
  await client.event('terminated');
  assert.match(client.text(), /Teclado custa 250\.0\nMouse custa 120\.0\nCabo custa 30\.0/);
  await client.end();
});

test('para em exceção não tratada, com o programa no terminal', options, async () => {
  const file = path.join(dir, 'Erro.kt');
  fs.writeFileSync(file, 'fun main() {\n    val texto = "abc"\n    println(texto.toInt())\n}\n');
  const outputDir = path.join(dir, 'erro');
  const built = await compile({ tools, sources: [file], classpath: [], args: [], cwd: dir, outputDir });
  const client = new Client();
  await client.start([], { built, mainClass: 'ErroKt', sourcePaths: [file], console: 'integratedTerminal' });
  const stop = await client.event('stopped');
  assert.equal(stop.reason, 'exception');
  const info = await client.request('exceptionInfo', { threadId: stop.threadId });
  assert.equal(info.exceptionId, 'java.lang.NumberFormatException');
  const { stackFrames } = await client.request('stackTrace', { threadId: stop.threadId });
  assert.equal(stackFrames.find((f) => f.source).line, 3);
  await client.end();
});

test('pausa um programa em laço', options, async () => {
  const file = path.join(dir, 'Laco.kt');
  fs.writeFileSync(file, 'fun main() {\n    println("pronto")\n    var n = 0L\n    while (true) {\n        n++\n        Thread.sleep(5)\n    }\n}\n');
  const built = await compile({ tools, sources: [file], classpath: [], args: [], cwd: dir, outputDir: path.join(dir, 'laco') });
  const client = new Client();
  await client.start([], { built, mainClass: 'LacoKt', sourcePaths: [file] });
  while (!client.text().includes('pronto')) await client.event('output').then((body) => client.seen.push(body.output));
  await client.request('pause', { threadId: 1 });
  const stop = await client.event('stopped');
  const { stackFrames } = await client.request('stackTrace', { threadId: stop.threadId });
  assert.ok(stackFrames.some((f) => f.source?.path === file));
  await client.end();
});

test('erros de compilação viram diagnósticos', options, async () => {
  const file = path.join(dir, 'Ruim.kt');
  fs.writeFileSync(file, 'fun main() {\n    val n: Int = "a"\n}\n');
  const result = await compile({ tools, sources: [file], classpath: [], args: [], cwd: dir, outputDir: path.join(dir, 'ruim') });
  assert.equal(result.ok, false);
  const [error] = result.diagnostics.filter((d) => d.severity === 'error');
  assert.equal(error.file, file);
  assert.equal(error.line, 2);
});

test('gera um JAR executável', options, async () => {
  const jar = path.join(dir, 'loja.jar');
  const result = await compile({ tools, sources: [main, shop], classpath: [], args: [], cwd: dir, outputDir: dir, jar });
  assert.ok(result.ok, result.output);
  const child = spawn(javaExecutable(tools.jdk), ['-jar', jar]);
  let text = '';
  child.stdout.on('data', (chunk) => (text += chunk));
  await new Promise((resolve) => child.on('close', resolve));
  assert.match(text, /Ana: 3 itens, total R\$ 522\.0/);
});
});
