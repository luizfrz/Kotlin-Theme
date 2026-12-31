# Kotlin Theme

Tema escuro e cores extras para **Kotlin**, scripts **Gradle (`.kts`)** e **Jetpack Compose**.

Projeto não oficial, sem vínculo com a JetBrains.

## O que colore

- Caminhos de `import` e `package`
- Chamadas como `android {`, `plugins {`, `implementation(...)` e `Column {`
- Variáveis, parâmetros, argumentos nomeados e propriedades (`libs.compose.ui`)
- Tipos e constantes

## Requisito

A extensão complementa uma gramática Kotlin já instalada. Instale também a
[Kotlin da JetBrains](https://marketplace.visualstudio.com/items?itemName=JetBrains.kotlin-server).
Sem uma gramática Kotlin, os arquivos ficam sem cores.

## Usar o tema

`Ctrl+K Ctrl+T` e escolha **Kotlin Theme**. As cores extras também funcionam com outros temas.

## Limitação

A análise é feita por padrões de texto, não pelo compilador: em construções
incomuns uma palavra pode receber a cor errada.
