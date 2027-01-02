'use strict';

const fs = require('fs');
const path = require('path');
const vscode = require('vscode');
const { openColorPanel } = require('./colorPanel');
const compiler = require('./compiler');
const sources = require('./sources');
const toolchain = require('./toolchain');

const DEBUG_TYPE = 'kotlinc';

let output;
let diagnostics;
let status;
let running; // AbortController da compilação em andamento

function activate(context) {
  output = vscode.window.createOutputChannel('Kotlin: compilador');
  diagnostics = vscode.languages.createDiagnosticCollection('kotlinc');
  status = vscode.window.createStatusBarItem('kotlinTheme.compiler', vscode.StatusBarAlignment.Left, 50);
  status.name = 'Kotlin: compilador';
  status.command = 'kotlinTheme.showOutput';
  setStatus('$(tools) Kotlin', 'Mostrar a saída do compilador Kotlin');

  const command = (name, action) => vscode.commands.registerCommand('kotlinTheme.' + name, async (...args) => {
    try {
      return await action(...args);
    } catch (error) {
      output.appendLine(String(error.stack || error));
      vscode.window.showErrorMessage('Kotlin: ' + error.message);
    }
  });

  context.subscriptions.push(
    output, diagnostics, status,
    command('compile', async (uri) => { await compile(await pickFile(uri)); }),
    command('run', run),
    command('debug', debug),
    command('buildJar', buildJar),
    command('chooseColors', () => openColorPanel(context)),
    command('showOutput', () => output.show(true)),
    vscode.languages.registerCodeLensProvider({ language: 'kotlin', scheme: 'file' }, { provideCodeLenses }),
    vscode.debug.registerDebugConfigurationProvider(DEBUG_TYPE, {
      provideDebugConfigurations: () => [launchConfiguration('${file}')],
      resolveDebugConfiguration,
      resolveDebugConfigurationWithSubstitutedVariables,
    }),
    vscode.debug.registerDebugAdapterDescriptorFactory(DEBUG_TYPE, {
      createDebugAdapterDescriptor: () => new vscode.DebugAdapterExecutable(
        toolchain.javaExecutable(tools(false).jdk),
        ['-XX:TieredStopAtLevel=1', '--add-modules', 'jdk.jdi', context.asAbsolutePath('adapter/KotlinDebugAdapter.java')]
      ),
    }),
    vscode.workspace.onDidSaveTextDocument((document) => {
      if (document.languageId !== 'kotlin' || !document.fileName.endsWith('.kt')) return;
      if (vscode.workspace.isTrusted && settings(document.uri).get('compileOnSave')) {
        vscode.commands.executeCommand('kotlinTheme.compile', document.uri);
      }
    })
  );
}

function settings(uri) {
  return vscode.workspace.getConfiguration('kotlinTheme.compiler', uri);
}

function setStatus(text, tooltip) {
  status.text = text;
  status.tooltip = tooltip;
  status.show();
}

/** JDK e Kotlin em uso. Lança um erro explicando o que falta. */
function tools(needsKotlin = true) {
  const config = settings();
  const jdk = toolchain.findJdk(config.get('javaHome'));
  if (!jdk) {
    throw new Error(`JDK ${toolchain.MIN_JAVA} ou superior não encontrado. Instale um JDK ou informe a pasta em "kotlinTheme.compiler.javaHome".`);
  }
  const kotlin = toolchain.findKotlin(config.get('kotlinHome'));
  if (!kotlin && needsKotlin) {
    throw new Error('Compilador Kotlin não encontrado. Instale o kotlinc ou informe a pasta em "kotlinTheme.compiler.kotlinHome".');
  }
  return { jdk, kotlin };
}

function requireTrust() {
  if (!vscode.workspace.isTrusted) throw new Error('Confie nesta pasta (Workspace Trust) para compilar e executar código.');
}

/** Arquivo Kotlin alvo: o indicado pelo comando ou o do editor ativo. */
async function pickFile(uri) {
  const target = uri instanceof vscode.Uri ? uri : vscode.window.activeTextEditor?.document.uri;
  if (!target || target.scheme !== 'file' || !/\.kts?$/.test(target.fsPath)) {
    throw new Error('Abra um arquivo .kt salvo no disco.');
  }
  return target.fsPath;
}

function workspaceOf(file) {
  return vscode.workspace.getWorkspaceFolder(vscode.Uri.file(file))?.uri.fsPath;
}

async function saveAll() {
  const dirty = vscode.workspace.textDocuments.filter((d) => d.isDirty && !d.isUntitled && d.languageId === 'kotlin');
  await Promise.all(dirty.map((d) => d.save()));
}

/** Compila o arquivo e seu projeto. Devolve undefined se houver erros ou cancelamento. */
async function compile(file, jar) {
  requireTrust();
  if (file.endsWith('.kts')) throw new Error('Scripts .kts não são compilados: use "Kotlin: Executar".');
  const config = settings(vscode.Uri.file(file));
  const found = tools();
  const workspace = workspaceOf(file);
  const cwd = workspace || path.dirname(file);

  if (running) running.abort();
  const controller = (running = new AbortController());
  await saveAll();
  const files = sources.sourcesFor(file, workspace, config.get('scope'));
  const classpath = compiler.expandClasspath(config.get('classpath'), cwd);
  const started = Date.now();
  output.clear();
  output.appendLine(`Kotlin: ${found.kotlin}\nJDK:    ${found.jdk}\nCompilando ${files.length} arquivo(s)...\n`);
  setStatus('$(sync~spin) Kotlin: compilando', 'Compilando...');

  let result;
  try {
    result = await vscode.window.withProgress(
      { location: vscode.ProgressLocation.Window, title: 'Compilando Kotlin' },
      () => compiler.compile({
        tools: found, sources: files, classpath, args: config.get('args'), cwd, jar,
        outputDir: path.resolve(cwd, toolchain.expandHome(config.get('outputDirectory'))),
        onOutput: (text) => output.append(text), signal: controller.signal,
      })
    );
  } catch (error) {
    if (running === controller) setStatus('$(tools) Kotlin', 'Compilação interrompida');
    if (error.name === 'AbortError') return undefined;
    throw error;
  } finally {
    if (running === controller) running = undefined;
  }

  publish(result.diagnostics);
  const seconds = ((Date.now() - started) / 1000).toFixed(1);
  const errors = result.diagnostics.filter((d) => d.severity === 'error').length;
  output.appendLine(`\n${result.ok ? 'Compilação concluída' : 'Compilação falhou'} em ${seconds}s: ${result.target}`);
  if (!result.ok) {
    setStatus(`$(error) Kotlin: ${errors || 1} erro(s)`, 'A compilação falhou. Clique para ver a saída.');
    if (errors) vscode.commands.executeCommand('workbench.actions.view.problems');
    else output.show(true);
    return undefined;
  }
  const warnings = result.diagnostics.length;
  setStatus(`$(check) Kotlin: ${seconds}s`, `Compilado em ${seconds}s` + (warnings ? `, ${warnings} aviso(s)` : ''));
  return { ...result, tools: found, files, cwd, classpath };
}

function publish(items) {
  const severities = {
    error: vscode.DiagnosticSeverity.Error,
    warning: vscode.DiagnosticSeverity.Warning,
    info: vscode.DiagnosticSeverity.Information,
  };
  const byFile = new Map();
  for (const item of items) {
    const line = item.line - 1;
    const column = item.column - 1;
    const diagnostic = new vscode.Diagnostic(
      new vscode.Range(line, column, line, column + item.length), item.message, severities[item.severity]
    );
    diagnostic.source = 'kotlinc';
    byFile.set(item.file, [...(byFile.get(item.file) || []), diagnostic]);
  }
  diagnostics.clear();
  for (const [file, list] of byFile) diagnostics.set(vscode.Uri.file(file), list);
}

function requireMain(file) {
  const main = sources.findMain(file, fs.readFileSync(file, 'utf8'));
  if (!main) throw new Error(`Nenhuma função main encontrada em ${path.basename(file)}.`);
  return main.mainClass;
}

async function run(uri) {
  requireTrust();
  const file = await pickFile(uri);
  let command;
  let cwd;
  let found;
  if (file.endsWith('.kts')) {
    if (file.endsWith('.gradle.kts')) throw new Error('Scripts do Gradle são executados pelo próprio Gradle.');
    await saveAll();
    found = tools();
    cwd = workspaceOf(file) || path.dirname(file);
    command = compiler.compilerCommand(found, ['-script', file]);
  } else {
    await saveAll();
    const mainClass = requireMain(file);
    const built = await compile(file);
    if (!built) return;
    ({ cwd, tools: found } = built);
    command = [
      '-Dfile.encoding=UTF-8',
      '-cp', compiler.runtimeClasspath(found, built.target, built.classpath).join(path.delimiter),
      mainClass,
    ];
  }
  const task = new vscode.Task(
    { type: 'kotlinTheme.run' }, vscode.TaskScope.Workspace, path.basename(file), 'Kotlin',
    new vscode.ProcessExecution(toolchain.javaExecutable(found.jdk), command, { cwd })
  );
  task.presentationOptions = { echo: false, focus: true, clear: true, panel: vscode.TaskPanelKind.Dedicated };
  await vscode.tasks.executeTask(task);
}

async function debug(uri) {
  requireTrust();
  const file = await pickFile(uri);
  await vscode.debug.startDebugging(vscode.workspace.getWorkspaceFolder(vscode.Uri.file(file)), launchConfiguration(file));
}

async function buildJar(uri) {
  const file = await pickFile(uri);
  const cwd = workspaceOf(file) || path.dirname(file);
  const directory = path.resolve(cwd, toolchain.expandHome(settings(vscode.Uri.file(file)).get('outputDirectory')));
  const built = await compile(file, path.join(directory, path.basename(file, path.extname(file)) + '.jar'));
  if (built) vscode.window.showInformationMessage(`JAR gerado: ${path.relative(cwd, built.target)}`);
}

function launchConfiguration(file) {
  return { type: DEBUG_TYPE, request: 'launch', name: 'Kotlin: depurar arquivo', file };
}

/** F5 sem launch.json chega aqui com a configuração vazia. */
function resolveDebugConfiguration(folder, config) {
  if (!config.type && !config.request && !config.name) {
    if (vscode.window.activeTextEditor?.document.languageId !== 'kotlin') return undefined;
    return launchConfiguration('${file}');
  }
  return config;
}

/** Compila antes de depurar e completa o que o adaptador precisa. */
async function resolveDebugConfigurationWithSubstitutedVariables(folder, config) {
  try {
    requireTrust();
    if (config.request === 'attach') {
      const root = folder?.uri.fsPath;
      return { ...config, sourcePaths: config.sourcePaths || (root ? sources.listKotlin(root) : []) };
    }
    if (!config.file || !config.file.endsWith('.kt')) throw new Error('Informe em "file" o arquivo .kt que contém o main.');
    await saveAll();
    const mainClass = config.mainClass || requireMain(config.file);
    const built = await compile(config.file);
    if (!built) return undefined;
    return {
      console: 'integratedTerminal',
      cwd: built.cwd,
      ...config,
      mainClass,
      javaExec: toolchain.javaExecutable(built.tools.jdk),
      classPath: compiler.runtimeClasspath(built.tools, built.target, built.classpath),
      sourcePaths: built.files,
    };
  } catch (error) {
    vscode.window.showErrorMessage('Kotlin: ' + error.message);
    return undefined;
  }
}

function provideCodeLenses(document) {
  if (!document.fileName.endsWith('.kt') || !settings(document.uri).get('codeLens')) return [];
  const main = sources.findMain(document.fileName, document.getText());
  if (!main) return [];
  const position = document.positionAt(main.offset);
  const range = new vscode.Range(position, position);
  return [
    new vscode.CodeLens(range, { title: '$(play) Executar', command: 'kotlinTheme.run', arguments: [document.uri] }),
    new vscode.CodeLens(range, { title: '$(debug-alt) Depurar', command: 'kotlinTheme.debug', arguments: [document.uri] }),
  ];
}

function deactivate() {
  if (running) running.abort();
}

module.exports = { activate, deactivate };
