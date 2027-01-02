'use strict';
// Cores da sintaxe: o que pode ser escolhido e como isso vira configuração do VS Code.

const THEME = 'Kotlin Theme';
const SECTION = `[${THEME}]`;
const PREFIX = `${THEME}: `;

// "scopes" repete os escopos do tema; "semantic" cobre as cores vindas de um servidor de linguagem.
const ELEMENTS = [
  { id: 'keyword', label: 'Palavras-chave e modificadores', scopes: ['keyword', 'storage', 'storage.type', 'storage.modifier'], semantic: [] },
  { id: 'operator', label: 'Operadores e pontuação', scopes: ['keyword.operator', 'punctuation'], semantic: [] },
  { id: 'string', label: 'Strings', scopes: ['string', 'punctuation.definition.string'], semantic: [] },
  { id: 'constant', label: 'Números, constantes e escapes', scopes: ['constant.numeric', 'constant.language', 'constant.other', 'constant.character.escape'], semantic: ['enumMember'] },
  { id: 'function', label: 'Funções e chamadas', scopes: ['entity.name.function', 'support.function'], semantic: ['function', 'method'] },
  { id: 'type', label: 'Tipos, classes e pacotes', scopes: ['entity.name.type', 'entity.name.class', 'support.type', 'support.class', 'entity.name.namespace'], semantic: ['namespace', 'class', 'interface', 'enum', 'type'] },
  { id: 'annotation', label: 'Anotações', scopes: ['entity.name.function.annotation', 'punctuation.definition.annotation'], semantic: [] },
  { id: 'variable', label: 'Variáveis', scopes: ['variable', 'variable.other.readwrite', 'variable.other.interpolated'], semantic: ['variable'] },
  { id: 'parameter', label: 'Parâmetros e argumentos nomeados', scopes: ['variable.parameter'], semantic: ['parameter'] },
  { id: 'property', label: 'Propriedades', scopes: ['variable.other.property'], semantic: ['property'] },
  { id: 'comment', label: 'Comentários', scopes: ['comment', 'punctuation.definition.comment'], semantic: [] },
];

const palette = (...colors) => Object.fromEntries(ELEMENTS.map((element, i) => [element.id, colors[i]]));

// Na ordem de ELEMENTS. A paleta padrão é o próprio tema, sem nenhuma personalização.
const PALETTES = {
  Padrão: {},
  Suave: palette('#b8a1d9', '#9fb8c8', '#a9c7a0', '#d9ab8c', '#93b0d6', '#d8c292', '#9fb8c8', '#d0d4e0', '#d9ab8c', '#a8c5c9', '#727a94'),
  Vibrante: palette('#ff6ac1', '#5af2ff', '#7dff8a', '#ffa24d', '#5cb3ff', '#ffe14d', '#c58cff', '#ffffff', '#ffb870', '#5af2ff', '#8088a8'),
  'Alto contraste': palette('#e5b3ff', '#ffffff', '#b8ff9e', '#ffc09e', '#a6d1ff', '#ffe08a', '#9ef0ff', '#ffffff', '#ffc09e', '#9ef0ff', '#b4bad0'),
};

function isColor(value) {
  return typeof value === 'string' && /^#[0-9a-f]{6}$/i.test(value);
}

/** Cores originais, lidas do arquivo do tema. */
function defaults(theme) {
  return Object.fromEntries(ELEMENTS.map(({ id, scopes }) => [
    id, theme.tokenColors.find((rule) => rule.scope.includes(scopes[0])).settings.foreground,
  ]));
}

const isOurs = (rule) => typeof rule?.name === 'string' && rule.name.startsWith(PREFIX);

/** Cores escolhidas pelo painel que estão gravadas em editor.tokenColorCustomizations. */
function chosen(tokens) {
  const result = {};
  for (const rule of tokens?.[SECTION]?.textMateRules || []) {
    const id = isOurs(rule) && rule.name.slice(PREFIX.length);
    if (id && ELEMENTS.some((e) => e.id === id) && isColor(rule.settings?.foreground)) result[id] = rule.settings.foreground;
  }
  return result;
}

/** Troca "key" em um objeto de configuração, removendo-a (e o objeto) quando fica vazia. */
function withEntry(object, key, value) {
  const result = { ...object };
  const empty = value === undefined || Object.keys(value).length === 0;
  if (empty) delete result[key];
  else result[key] = value;
  return Object.keys(result).length ? result : undefined;
}

/**
 * Novos valores das duas configurações para as cores pedidas.
 * Regras escritas à mão pelo usuário são mantidas.
 */
function customize(tokens, semantic, colors) {
  const before = chosen(tokens);
  const section = tokens?.[SECTION];
  const rules = [
    ...ELEMENTS.filter(({ id }) => isColor(colors[id])).map(({ id, scopes }) => ({
      name: PREFIX + id, scope: scopes, settings: { foreground: colors[id] },
    })),
    ...(section?.textMateRules || []).filter((rule) => !isOurs(rule)),
  ];

  const semanticSection = semantic?.[SECTION];
  const semanticRules = { ...semanticSection?.rules };
  for (const { id, semantic: types } of ELEMENTS) {
    for (const type of types) {
      if (isColor(colors[id])) semanticRules[type] = colors[id];
      else if (before[id] && semanticRules[type] === before[id]) delete semanticRules[type];
    }
  }
  return {
    tokens: withEntry(tokens, SECTION, withEntry(section, 'textMateRules', rules)),
    semantic: withEntry(semantic, SECTION, withEntry(semanticSection, 'rules', semanticRules)),
  };
}

module.exports = { ELEMENTS, PALETTES, THEME, chosen, customize, defaults, isColor };
