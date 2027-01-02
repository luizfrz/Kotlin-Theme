'use strict';
const assert = require('node:assert');
const test = require('node:test');
const { ELEMENTS, PALETTES, chosen, customize, defaults, isColor } = require('../src/colors');
const theme = require('../themes/kotlin-theme-color-theme.json');

const SECTION = '[Kotlin Theme]';

test('todo elemento tem cor no tema e nas paletas', () => {
  const original = defaults(theme);
  for (const { id } of ELEMENTS) {
    assert.ok(isColor(original[id]), id);
    for (const [name, colors] of Object.entries(PALETTES)) if (name !== 'Padrão') assert.ok(isColor(colors[id]), `${name}: ${id}`);
  }
});

test('grava, lê e restaura sem tocar no que é do usuário', () => {
  const mine = { scope: 'comment.line', settings: { foreground: '#111111' } };
  const tokens = { comments: '#222222', '[Outro]': { strings: '#333333' }, [SECTION]: { textMateRules: [mine] } };
  const semantic = { [SECTION]: { rules: { property: '#444444' } } };

  const saved = customize(tokens, semantic, { function: '#abcdef' });
  assert.deepEqual(chosen(saved.tokens), { function: '#abcdef' });
  assert.deepEqual(saved.semantic[SECTION].rules, { property: '#444444', function: '#abcdef', method: '#abcdef' });
  assert.deepEqual(saved.tokens[SECTION].textMateRules.at(-1), mine);

  const restored = customize(saved.tokens, saved.semantic, {});
  assert.deepEqual(restored, { tokens, semantic });
});

test('restaurar tudo não deixa configuração vazia', () => {
  const saved = customize(undefined, undefined, PALETTES.Vibrante);
  assert.deepEqual(chosen(saved.tokens), PALETTES.Vibrante);
  assert.deepEqual(customize(saved.tokens, saved.semantic, {}), { tokens: undefined, semantic: undefined });
});
