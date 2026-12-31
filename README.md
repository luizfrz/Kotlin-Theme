# Kotlin Theme

Tema escuro para o VS Code, com regras extras de destaque de sintaxe para **Kotlin**, scripts **Gradle (`.kts`)** e **Jetpack Compose**.

> Projeto não oficial, sem vínculo com a JetBrains.

## Sumário

- [O que a extensão entrega](#o-que-a-extensão-entrega)
- [Requisitos](#requisitos)
- [Instalação](#instalação)
- [Como usar](#como-usar)
- [Paleta](#paleta)
- [O que as regras extras reconhecem](#o-que-as-regras-extras-reconhecem)
- [Personalização](#personalização)
- [Limitações](#limitações)
- [Solução de problemas](#solução-de-problemas)
- [Desenvolvimento](#desenvolvimento)
- [Licença](#licença)

## O que a extensão entrega

A extensão tem duas partes independentes:

| Parte | Arquivo | Função |
| --- | --- | --- |
| Tema de cores | `themes/kotlin-theme-color-theme.json` | Cores do editor, da interface e da sintaxe |
| Gramática de injeção | `syntaxes/kotlin-extra.tmLanguage.json` | Classifica trechos de código Kotlin para que possam ser coloridos |

A gramática de injeção **complementa** uma gramática Kotlin já instalada, não a substitui. Como usa nomes de escopo padrão do TextMate, suas regras também valem com outros temas.

A extensão também associa os arquivos `.kt` e `.kts` à linguagem Kotlin.

## Requisitos

- VS Code **1.90** ou superior.
- Uma extensão que forneça a gramática Kotlin (escopo `source.kotlin`), por exemplo a [Kotlin da JetBrains](https://marketplace.visualstudio.com/items?itemName=JetBrains.kotlin-server).

Sem essa gramática, as regras extras não têm onde ser aplicadas e o código Kotlin fica sem cores.

## Instalação

### A partir do código-fonte

É preciso ter o [Node.js](https://nodejs.org) instalado.

```sh
git clone https://github.com/luizfrz/Kotlin-Theme.git
cd Kotlin-Theme
npx @vscode/vsce package
code --install-extension kotlin-theme-1.0.0.vsix
```

### A partir de um arquivo `.vsix`

No VS Code, abra a paleta de comandos (`Ctrl+Shift+P`), execute **Extensions: Install from VSIX...** e selecione o arquivo.

## Como usar

1. Pressione `Ctrl+K Ctrl+T` (no macOS, `Cmd+K Cmd+T`).
2. Escolha **Kotlin Theme**.
3. Abra um arquivo `.kt` ou `.kts`.

Trecho para conferir as cores:

```kotlin
package com.exemplo.app

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

private const val MAX_ITENS = 10

data class Usuario(val nome: String, val idade: Int)

@Composable
fun Saudacao(usuario: Usuario) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(text = "Olá, ${usuario.nome}")
    }
}
```

E um script Gradle:

```kotlin
plugins {
    alias(libs.plugins.android.application)
}

dependencies {
    implementation(libs.compose.ui)
}
```

## Paleta

### Sintaxe

| Elemento | Cor | Estilo |
| --- | --- | --- |
| Palavras-chave e modificadores | `#c792ea` | |
| Operadores e pontuação | `#89ddff` | |
| Strings | `#c3e88d` | |
| Números, constantes e escapes | `#f78c6c` | |
| Funções e chamadas | `#82aaff` | |
| Tipos, classes e pacotes | `#ffcb6b` | |
| Anotações | `#89ddff` | itálico |
| Variáveis | `#f07178` | |
| Parâmetros e argumentos nomeados | `#f78c6c` | |
| Propriedades | `#89ddff` | |
| Comentários | `#6d7391` | itálico |

A cor efetiva de cada elemento também depende dos escopos definidos pela gramática Kotlin instalada.

### Interface

| Área | Cor |
| --- | --- |
| Fundo do editor | `#1b1d27` |
| Texto do editor | `#d5d9e8` |
| Barra lateral, barra de atividades, barra de status, barra de título e painel | `#161821` |
| Linha atual | `#232634` |
| Seleção | `#3d4368` (50% de opacidade) |
| Cursor e borda da aba ativa | `#c792ea` |
| Borda de foco | `#7f52c7` (50% de opacidade) |
| Números de linha | `#454a63` |

## O que as regras extras reconhecem

| Regra | Exemplo | Classificado como |
| --- | --- | --- |
| `import` e `package` | `import a.b.Classe as C` | pacote, tipo, palavra-chave |
| Números decimais | `1_000`, `3.14f`, `10L` | número |
| Modificadores | `data class`, `inline fun`, `vararg itens:` | modificador |
| Constantes em maiúsculas (2 ou mais caracteres) | `MAX_ITENS` | constante |
| Chamadas iniciadas em maiúscula | `Column {`, `Text(...)` | função |
| Chamadas e blocos DSL | `android {`, `implementation(...)` | função |
| Argumentos nomeados | `text = "..."` | parâmetro |
| Nomes seguidos de `:` | `nome: String` | parâmetro |
| Tipo após `:` | `: String` | tipo |
| Membros após `.` | `libs.compose.ui` | propriedade |
| Demais nomes em maiúscula | `Modifier` | tipo |
| Demais nomes em minúscula | `usuario` | variável |

As regras são testadas nessa ordem de prioridade quando coincidem na mesma posição. Elas não são aplicadas dentro de comentários e strings.

## Personalização

É possível sobrescrever cores no `settings.json` sem editar a extensão:

```json
{
  "editor.tokenColorCustomizations": {
    "[Kotlin Theme]": {
      "textMateRules": [
        {
          "scope": "entity.name.function.kotlin",
          "settings": { "foreground": "#ffffff" }
        }
      ]
    }
  }
}
```

Para descobrir o escopo de um trecho, posicione o cursor sobre ele e execute **Developer: Inspect Editor Tokens and Scopes**.

## Limitações

- A análise é feita por expressões regulares, não pelo compilador. Em construções incomuns uma palavra pode receber a cor errada.
- A diferença entre tipo, chamada e constante é deduzida pela escrita do nome. Nomes fora das convenções do Kotlin podem ser classificados de forma incorreta.
- O tema ativa o destaque semântico. Se um servidor de linguagem estiver em execução, as cores dele podem substituir as da gramática.
- Há apenas a variante escura.

## Solução de problemas

**O código Kotlin está sem cores.**
Confira se há uma extensão com gramática Kotlin instalada e ativa. Veja [Requisitos](#requisitos).

**O indicador de linguagem não mostra Kotlin.**
Clique no nome da linguagem na barra de status e selecione **Kotlin**.

**As cores mudam alguns segundos depois de abrir o arquivo.**
É o destaque semântico do servidor de linguagem. Para desativá-lo:

```json
{
  "[kotlin]": {
    "editor.semanticHighlighting.enabled": false
  }
}
```

## Desenvolvimento

```text
.
├── package.json                  # manifesto da extensão
├── icon.png                      # ícone (128x128)
├── syntaxes/
│   └── kotlin-extra.tmLanguage.json
├── themes/
│   └── kotlin-theme-color-theme.json
├── CHANGELOG.md
└── LICENSE
```

Para testar alterações sem empacotar, execute na raiz do projeto:

```sh
code --extensionDevelopmentPath="$PWD"
```

Depois de editar o tema ou a gramática, execute **Developer: Reload Window** na janela de teste.

Sugestões e correções são bem-vindas pelas [issues do repositório](https://github.com/luizfrz/Kotlin-Theme/issues). Ao relatar uma cor errada, inclua o trecho de código e o resultado de **Inspect Editor Tokens and Scopes**.

O histórico de versões está no [CHANGELOG](CHANGELOG.md).

## Licença

Distribuído sob a [licença MIT](LICENSE).
