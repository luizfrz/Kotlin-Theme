'use strict';
// Painel de escolha das cores da sintaxe.

const crypto = require('crypto');
const fs = require('fs');
const vscode = require('vscode');
const { ELEMENTS, PALETTES, THEME, chosen, customize, defaults, isColor } = require('./colors');

const TOKENS = 'editor.tokenColorCustomizations';
const SEMANTIC = 'editor.semanticTokenColorCustomizations';

let panel;
let saving = Promise.resolve();

const globalValue = (key) => vscode.workspace.getConfiguration().inspect(key)?.globalValue;
const activeTheme = () => vscode.workspace.getConfiguration('workbench').get('colorTheme');

/** Grava uma alteração por vez, sempre a partir do que está salvo. */
function save(change) {
  saving = saving.then(async () => {
    const tokens = globalValue(TOKENS);
    const next = customize(tokens, globalValue(SEMANTIC), change(chosen(tokens)));
    const config = vscode.workspace.getConfiguration();
    await config.update(TOKENS, next.tokens, vscode.ConfigurationTarget.Global);
    await config.update(SEMANTIC, next.semantic, vscode.ConfigurationTarget.Global);
  }).catch((error) => {
    vscode.window.showErrorMessage('Kotlin: não foi possível salvar as cores. ' + error.message);
  }).then(sendState);
  return saving;
}

function sendState() {
  panel?.webview.postMessage({ colors: chosen(globalValue(TOKENS)), active: activeTheme() === THEME });
}

function onMessage(message) {
  if (message.type === 'ready') sendState();
  if (message.type === 'activate') {
    vscode.workspace.getConfiguration('workbench').update('colorTheme', THEME, vscode.ConfigurationTarget.Global);
  }
  if (message.type === 'palette' && Object.hasOwn(PALETTES, message.name)) save(() => PALETTES[message.name]);
  if (message.type === 'color' && ELEMENTS.some((e) => e.id === message.id)) {
    save((colors) => ({ ...colors, [message.id]: isColor(message.color) ? message.color.toLowerCase() : undefined }));
  }
}

function openColorPanel(context) {
  if (panel) return panel.reveal();
  const theme = JSON.parse(fs.readFileSync(context.asAbsolutePath('themes/kotlin-theme-color-theme.json'), 'utf8'));
  panel = vscode.window.createWebviewPanel('kotlinTheme.colors', 'Cores do Kotlin', vscode.ViewColumn.Active, { enableScripts: true, localResourceRoots: [] });
  panel.webview.html = html(defaults(theme), theme.colors);
  const listeners = [
    panel.webview.onDidReceiveMessage(onMessage),
    vscode.workspace.onDidChangeConfiguration((event) => {
      if (event.affectsConfiguration(TOKENS) || event.affectsConfiguration('workbench.colorTheme')) sendState();
    }),
  ];
  panel.onDidDispose(() => {
    panel = undefined;
    listeners.forEach((listener) => listener.dispose());
  });
}

// Cada par [elemento, texto] é um trecho colorido; texto solto usa a cor do editor.
const SAMPLE = [
  [['comment', '// Prévia das cores']],
  [['annotation', '@Composable']],
  [['keyword', 'fun '], ['function', 'Saudacao'], ['operator', '('], ['parameter', 'usuario'], ['operator', ': '], ['type', 'Usuario'], ['operator', ') {']],
  ['    ', ['keyword', 'val '], ['variable', 'limite'], ['operator', ' = '], ['constant', '10']],
  ['    ', ['keyword', 'if '], ['operator', '('], ['variable', 'usuario'], ['operator', '.'], ['property', 'idade'], ['operator', ' > '], ['variable', 'limite'], ['operator', ') {']],
  ['        ', ['function', 'Text'], ['operator', '('], ['parameter', 'text'], ['operator', ' = '], ['string', '"Olá, Kotlin"'], ['operator', ')']],
  ['    ', ['operator', '}']],
  [['operator', '}']],
];

function escape(text) {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

function html(original, ui) {
  const nonce = crypto.randomBytes(16).toString('hex');
  const sample = SAMPLE.map((line) => line.map((part) => typeof part === 'string'
    ? part : `<span data-sample="${part[0]}">${escape(part[1])}</span>`).join('')).join('\n');
  const rows = ELEMENTS.map(({ id, label }) => `
    <div class="row" data-id="${id}">
      <input type="color" id="${id}" value="${original[id]}">
      <label for="${id}">${label}</label>
      <input type="text" maxlength="7" spellcheck="false" aria-label="Código da cor: ${label}">
      <button class="reset secondary" aria-label="Restaurar: ${label}">Restaurar</button>
    </div>`).join('');
  const palettes = Object.entries(PALETTES).map(([name, colors]) => {
    const dots = ['keyword', 'function', 'string', 'type'].map((id) => `<i data-dot="${colors[id] || original[id]}"></i>`).join('');
    return `<button class="secondary palette" data-name="${name}">${dots}${name}</button>`;
  }).join('');
  return `<!DOCTYPE html>
<html lang="pt-BR">
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-${nonce}'; script-src 'nonce-${nonce}'">
<title>Cores do Kotlin</title>
<style nonce="${nonce}">
  body { max-width: 1000px; padding: 8px 24px 24px; }
  h1 { font-size: 1.5em; font-weight: 600; margin: 12px 0 4px; }
  p { margin: 0 0 16px; color: var(--vscode-descriptionForeground); }
  button { font: inherit; padding: 4px 10px; border: 1px solid var(--vscode-button-border, transparent); border-radius: 3px; cursor: pointer;
    color: var(--vscode-button-foreground); background: var(--vscode-button-background); }
  button.secondary { color: var(--vscode-button-secondaryForeground); background: var(--vscode-button-secondaryBackground); }
  button.secondary:hover { background: var(--vscode-button-secondaryHoverBackground); }
  :focus-visible { outline: 1px solid var(--vscode-focusBorder); outline-offset: 1px; }
  #inactive { display: flex; gap: 12px; align-items: center; margin-bottom: 16px; }
  #inactive[hidden] { display: none; }
  #palettes { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 20px; }
  .palette i { display: inline-block; width: 10px; height: 10px; border-radius: 50%; margin-right: 4px; }
  main { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(400px, 100%), 1fr)); gap: 24px; align-items: start; }
  .row { display: grid; grid-template-columns: 32px 1fr 76px 82px; gap: 10px; align-items: center; min-height: 34px; }
  input[type=color] { width: 32px; height: 24px; padding: 0; border: none; background: none; cursor: pointer; }
  input[type=text] { font-family: var(--vscode-editor-font-family); padding: 3px 6px; min-width: 0; color: var(--vscode-input-foreground);
    background: var(--vscode-input-background); border: 1px solid var(--vscode-input-border, transparent); }
  input[type=text].invalid { border-color: var(--vscode-inputValidation-errorBorder); }
  .reset { visibility: hidden; }
  .row.changed .reset { visibility: visible; }
  pre { margin: 0; padding: 16px; overflow-x: auto; border-radius: 6px; line-height: 1.5; font-family: var(--vscode-editor-font-family);
    font-size: var(--vscode-editor-font-size); background: ${ui['editor.background']}; color: ${ui['editor.foreground']}; }
  [data-sample=annotation], [data-sample=comment] { font-style: italic; }
</style>
</head>
<body>
<h1>Cores da sintaxe</h1>
<p>Cada escolha é salva na hora e vale para o ${THEME}.</p>
<div id="inactive" hidden><span>O ${THEME} não está ativo.</span><button id="activate">Ativar o tema</button></div>
<div id="palettes">${palettes}</div>
<main>
  <div>${rows}</div>
  <pre>${sample}</pre>
</main>
<script nonce="${nonce}">
  const vscode = acquireVsCodeApi();
  const original = ${JSON.stringify(original)};
  const rows = [...document.querySelectorAll('.row')];

  function paint(id, color) {
    document.querySelectorAll('[data-sample=' + id + ']').forEach((e) => { e.style.color = color; });
  }
  function show(row, color) {
    const [picker, text] = row.querySelectorAll('input');
    picker.value = color;
    text.value = color;
    text.classList.remove('invalid');
    paint(row.dataset.id, color);
  }
  function save(id, color) { vscode.postMessage({ type: 'color', id, color }); }

  for (const row of rows) {
    const id = row.dataset.id;
    const [picker, text] = row.querySelectorAll('input');
    show(row, original[id]);
    picker.addEventListener('input', () => show(row, picker.value));
    picker.addEventListener('change', () => save(id, picker.value));
    text.addEventListener('change', () => {
      const color = text.value.trim().replace(/^#?/, '#').toLowerCase();
      if (!/^#[0-9a-f]{6}$/.test(color)) return text.classList.add('invalid');
      show(row, color);
      save(id, color);
    });
    row.querySelector('.reset').addEventListener('click', () => save(id, null));
  }
  document.querySelectorAll('[data-dot]').forEach((e) => { e.style.background = e.dataset.dot; });
  document.querySelectorAll('.palette').forEach((button) => {
    button.addEventListener('click', () => vscode.postMessage({ type: 'palette', name: button.dataset.name }));
  });
  document.getElementById('activate').addEventListener('click', () => vscode.postMessage({ type: 'activate' }));
  window.addEventListener('message', ({ data }) => {
    document.getElementById('inactive').hidden = data.active;
    for (const row of rows) {
      const id = row.dataset.id;
      row.classList.toggle('changed', id in data.colors);
      show(row, data.colors[id] || original[id]);
    }
  });
  vscode.postMessage({ type: 'ready' });
</script>
</body>
</html>`;
}

module.exports = { openColorPanel };
