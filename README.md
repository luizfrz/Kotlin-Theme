# Kotlin Theme

<img src="icon.png" width="128" alt="Ícone: camaleão feito de linhas de código">

Compila, executa e depura **Kotlin** no VS Code, com um tema escuro e destaque de sintaxe extra para Kotlin, scripts **Gradle (`.kts`)** e **Jetpack Compose**.

> Projeto não oficial, sem vínculo com a JetBrains.

![Depurador parado em um breakpoint, com as variáveis e a pilha de chamadas](docs/debug.png)

## Sumário

- [O que a extensão entrega](#o-que-a-extensão-entrega)
- [Como funciona](#como-funciona)
- [Requisitos](#requisitos)
- [Instalação](#instalação)
- [Primeiros passos](#primeiros-passos)
- [Compilar](#compilar)
- [Executar](#executar)
- [Depurar](#depurar)
- [Configurações](#configurações)
- [Tema](#tema)
- [Escolher as cores](#escolher-as-cores)
- [Paleta](#paleta)
- [O que as regras extras reconhecem](#o-que-as-regras-extras-reconhecem)
- [Personalização](#personalização)
- [Limitações](#limitações)
- [Solução de problemas](#solução-de-problemas)
- [Desenvolvimento](#desenvolvimento)
- [Licença](#licença)

## O que a extensão entrega

| Parte | Função |
| --- | --- |
| Compilador | Chama o `kotlinc` oficial instalado na máquina e mostra erros e avisos no painel **Problemas** |
| Execução | Roda o `main` de um `.kt` ou um script `.kts` no terminal, e gera JAR executável |
| Depurador | Breakpoints, passos, variáveis, expressões e exceções, com um adaptador próprio sobre a JDI do JDK |
| Tema e gramática | Cores do editor e regras extras de sintaxe |
| Seletor de cores | Painel para trocar a cor de cada elemento da sintaxe, com prévia e paletas prontas |

A extensão não traz um compilador embutido: ela integra o `kotlinc` ao editor.

## Como funciona

Ao abrir um arquivo Kotlin, o VS Code ativa a extensão. A partir daí, cada parte segue um caminho:

**Compilar e executar**

1. A extensão localiza o JDK e o `kotlinc` na máquina.
2. Salva os arquivos Kotlin abertos e decide quais `.kt` entram na compilação.
3. Roda o `kotlinc`, que gera as classes em `build/kotlinc-classes`.
4. Lê a saída do compilador e transforma cada erro ou aviso em um item do painel **Problemas**.
5. Em **Executar**, inicia o programa com o `java` do JDK, no terminal.

**Depurar**

1. Compila como acima. Se houver erro, a depuração não começa.
2. Inicia o programa suspenso e ligado ao depurador por uma conexão local.
3. Um adaptador em Java se conecta ao programa pela JDI e conversa com o VS Code pelo Debug Adapter Protocol.
4. O adaptador traduz os dois lados: um clique na margem vira um breakpoint na JVM, e os objetos da JVM viram as variáveis mostradas no painel.

**Colorir**

1. A gramática Kotlin instalada divide o código em elementos, e a gramática extra refina essa divisão.
2. O tema dá uma cor a cada elemento.
3. As cores escolhidas no painel são gravadas nas suas configurações e têm prioridade sobre as do tema.

A extensão não acessa a internet nem envia dados: tudo roda na sua máquina.

## Requisitos

- VS Code **1.90** ou superior.
- **JDK 17** ou superior (um JRE não basta, pois o depurador usa a JDI).
- **Compilador Kotlin** (`kotlinc`), disponível em [kotlinlang.org](https://kotlinlang.org/docs/command-line.html).
- Uma extensão que forneça a gramática Kotlin (escopo `source.kotlin`), por exemplo a [Kotlin da JetBrains](https://marketplace.visualstudio.com/items?itemName=JetBrains.kotlin-server). Sem ela, o código fica sem cores, mas compilar e depurar continuam funcionando.

O JDK e o `kotlinc` são procurados em `JAVA_HOME`, `KOTLIN_HOME`, no `PATH` e nas pastas de instalação comuns (SDKMAN, Homebrew, `/usr/lib/jvm`, `/opt`, `~/.local/opt` e outras). Se não forem encontrados, informe as pastas nas [configurações](#configurações).

Para usar só o tema, JDK e `kotlinc` são dispensáveis.

## Instalação

### A partir do código-fonte

É preciso ter o [Node.js](https://nodejs.org) instalado.

```sh
git clone https://github.com/luizfrz/Kotlin-Theme.git
cd Kotlin-Theme
npx @vscode/vsce package
code --install-extension kotlin-theme-1.2.0.vsix
```

### A partir de um arquivo `.vsix`

No VS Code, abra a paleta de comandos (`Ctrl+Shift+P`), execute **Extensions: Install from VSIX...** e selecione o arquivo.

## Primeiros passos

1. Abra a pasta [`exemplo`](exemplo) no VS Code e confirme que confia nela.
2. Abra `src/Main.kt`.
3. Clique em **Executar** ou **Depurar**, acima da função `main`.

![Editor com os atalhos Executar e Depurar acima do main](docs/editor.png)

Os mesmos comandos estão no botão ▷ do editor e na paleta de comandos:

| Comando | O que faz |
| --- | --- |
| **Kotlin: Compilar** | Compila e atualiza o painel Problemas |
| **Kotlin: Executar** | Compila e roda no terminal; em `.kts`, roda o script |
| **Kotlin: Depurar** | Compila e inicia o depurador |
| **Kotlin: Gerar JAR executável** | Gera um `.jar` com a biblioteca padrão do Kotlin incluída |
| **Kotlin: Escolher cores da sintaxe** | Abre o painel de cores |
| **Kotlin: Mostrar saída do compilador** | Abre a saída completa do `kotlinc` |

## Compilar

Os erros do `kotlinc` aparecem sublinhados no código e no painel **Problemas**. A barra de status mostra o resultado e o tempo.

![Erros de compilação no painel Problemas](docs/problemas.png)

**Quais arquivos são compilados.** Se o arquivo está dentro de `src`, todos os `.kt` de `src` (ou de `src/main/kotlin`) são compilados juntos. Fora de `src`, só o arquivo atual. Pastas `test` e de saída são ignoradas. Para mudar, use `kotlinTheme.compiler.scope`.

**Bibliotecas.** Os `.jar` da pasta `libs` entram no classpath automaticamente. Para outras, use `kotlinTheme.compiler.classpath`.

**Saída.** As classes ficam em `build/kotlinc-classes`, recriada a cada compilação, e os JARs em `build`. O JAR não inclui as bibliotecas do classpath.

![Aviso de JAR gerado](docs/jar.png)

## Executar

O programa roda no terminal integrado e aceita entrada do teclado.

![Programa executado no terminal](docs/executar.png)

Scripts `.kts` rodam direto, sem gerar arquivos:

![Script .kts executado no terminal](docs/script.png)

## Depurar

Clique à esquerda do número da linha para criar um breakpoint e use **Depurar**. Com um arquivo Kotlin aberto, `F5` também funciona; se houver outro depurador Kotlin instalado, escolha **Kotlin (kotlinc)**.

| Recurso | Como usar |
| --- | --- |
| Breakpoint condicional | `nome == "Mouse" && quantidade >= 2` |
| Contagem de passagens | `5`, `>= 5` ou `% 2` |
| Logpoint | `{nome} custa {preco}` escreve no console sem parar |
| Passos | Avançar, entrar e sair; código interno do JDK e da stdlib é pulado |
| Variáveis | Listas, mapas e objetos expansíveis; variáveis `var` podem ser editadas |
| Expressões | No **Debug Console**, em **Watch** ou passando o mouse sobre o código |
| Exceções | Para nas não tratadas; as tratadas são opcionais, em **Breakpoints** |
| Pausa e conexão | Pausa um programa em execução ou conecta a uma JVM já aberta |

O **Debug Console** avalia expressões no ponto em que o programa parou:

![Expressões avaliadas no Debug Console](docs/debug-console.png)

Ao ocorrer uma exceção não tratada, o depurador para e mostra o tipo e a mensagem:

![Depurador parado em uma exceção](docs/excecao.png)

### `launch.json`

É opcional. Use-o para passar argumentos ou conectar a uma JVM:

```json
{
  "version": "0.2.0",
  "configurations": [
    {
      "type": "kotlinc",
      "request": "launch",
      "name": "Kotlin: depurar loja",
      "file": "${workspaceFolder}/src/Main.kt",
      "args": ["--verbose"],
      "vmArgs": ["-Xmx512m"],
      "env": { "AMBIENTE": "teste" }
    },
    {
      "type": "kotlinc",
      "request": "attach",
      "name": "Kotlin: conectar a uma JVM",
      "port": 5005
    }
  ]
}
```

Para o segundo caso, inicie o programa com `-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005`.

| Campo | Padrão | Função |
| --- | --- | --- |
| `mainClass` | deduzida do arquivo | Classe principal |
| `cwd` | pasta aberta | Pasta de trabalho |
| `console` | `integratedTerminal` | Também aceita `internalConsole` (sem entrada do teclado) e `externalTerminal` |
| `showToString` | `true` | Mostra objetos pelo `toString()`; desative se ele tiver efeitos colaterais |

## Configurações

| Configuração | Padrão | Função |
| --- | --- | --- |
| `kotlinTheme.compiler.kotlinHome` | automático | Pasta do Kotlin, a que contém `lib/kotlin-compiler.jar` |
| `kotlinTheme.compiler.javaHome` | automático | Pasta do JDK |
| `kotlinTheme.compiler.scope` | `auto` | `auto`, `file` ou `project` |
| `kotlinTheme.compiler.outputDirectory` | `build` | Pasta de saída |
| `kotlinTheme.compiler.classpath` | `["libs/*.jar"]` | Bibliotecas |
| `kotlinTheme.compiler.args` | `[]` | Argumentos extras do `kotlinc` |
| `kotlinTheme.compiler.compileOnSave` | `false` | Compila ao salvar |
| `kotlinTheme.compiler.codeLens` | `true` | Mostra **Executar** e **Depurar** acima do `main` |

## Tema

Pressione `Ctrl+K Ctrl+T` (no macOS, `Cmd+K Cmd+T`) e escolha **Kotlin Theme**.

A gramática de injeção **complementa** a gramática Kotlin instalada, não a substitui. Como usa nomes de escopo padrão do TextMate, suas regras também valem com outros temas.

## Escolher as cores

Execute **Kotlin: Escolher cores da sintaxe** na paleta de comandos (`Ctrl+Shift+P`) ou no menu ao lado do botão ▷.

![Painel de escolha das cores da sintaxe, com prévia](docs/cores.png)

- Clique no quadrado de cor ou digite o código, como `#82aaff`. A prévia e o editor mudam na hora.
- Use uma das paletas prontas: **Padrão**, **Suave**, **Vibrante** ou **Alto contraste**. Ela substitui as cores escolhidas antes.
- **Restaurar** volta um elemento à cor original; a paleta **Padrão** restaura todos.

As escolhas valem só para o **Kotlin Theme** e ficam no seu `settings.json`, em `editor.tokenColorCustomizations` e `editor.semanticTokenColorCustomizations`. Como o tema também colore outras linguagens, elas acompanham a mudança. Regras que você escreveu à mão em `textMateRules` são mantidas.

## Paleta

Cores originais do tema.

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

O [painel de cores](#escolher-as-cores) cobre os elementos principais. Para um ajuste mais fino, escreva regras no `settings.json`:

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

Compilador e depurador:

- Não leem `build.gradle.kts` nem baixam dependências. Em projetos Gradle, Maven ou Android, use as ferramentas próprias deles.
- O Kotlin é compilado para a JVM. Kotlin/Native, Kotlin/JS e fontes Java misturados não são suportados.
- As expressões do depurador são um subconjunto do Kotlin: literais, operadores, propriedades, índices e chamadas de métodos. Lambdas, funções de extensão e templates de string não são avaliados.
- Scripts `.kts` podem ser executados, mas não depurados.
- Se uma função inline chama a mesma lambda em mais de um ponto, o breakpoint dentro da lambda para só na primeira cópia.

Cores:

- A análise é feita por expressões regulares, não pelo compilador. Em construções incomuns uma palavra pode receber a cor errada.
- A diferença entre tipo, chamada e constante é deduzida pela escrita do nome. Nomes fora das convenções do Kotlin podem ser classificados de forma incorreta.
- O tema ativa o destaque semântico. Se um servidor de linguagem estiver em execução, as cores dele podem substituir as da gramática.
- Há apenas a variante escura.

## Solução de problemas

**"Compilador Kotlin não encontrado" ou "JDK 17 ou superior não encontrado".**
Informe a pasta em `kotlinTheme.compiler.kotlinHome` ou `kotlinTheme.compiler.javaHome`. VS Code instalado por Flatpak ou Snap não herda o `PATH` do terminal.

**O breakpoint fica cinza.**
A classe ainda não foi carregada ou a linha não tem código executável.

**Os comandos pedem para confiar na pasta.**
Compilar executa código da pasta, por isso exige o Workspace Trust.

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
├── icon.png                      # ícone (256x256), gerado de docs/icon.svg
├── src/
│   ├── extension.js              # comandos, CodeLens e configuração de depuração
│   ├── colors.js                 # elementos, paletas e gravação das cores
│   ├── colorPanel.js             # painel de escolha das cores
│   ├── compiler.js               # chamada do kotlinc e leitura dos erros
│   ├── sources.js                # arquivos a compilar e localização do main
│   └── toolchain.js              # detecção do JDK e do Kotlin
├── adapter/
│   └── KotlinDebugAdapter.java   # Debug Adapter Protocol sobre a JDI
├── syntaxes/                     # gramática de injeção
├── themes/                       # tema de cores
├── exemplo/                      # projeto de exemplo
├── docs/                         # imagens deste README
└── test/
```

Não há dependências nem etapa de build: o JDK executa o adaptador direto do fonte.

```sh
npm test
```

Os testes compilam o projeto de exemplo e conduzem sessões de depuração reais. Sem JDK ou `kotlinc`, essa parte é pulada.

Para testar alterações sem empacotar, execute na raiz do projeto:

```sh
code --extensionDevelopmentPath="$PWD"
```

Depois de editar o tema, a gramática ou o código, execute **Developer: Reload Window** na janela de teste.

Sugestões e correções são bem-vindas pelas [issues do repositório](https://github.com/luizfrz/Kotlin-Theme/issues). Ao relatar uma cor errada, inclua o trecho de código e o resultado de **Inspect Editor Tokens and Scopes**.

O histórico de versões está no [CHANGELOG](CHANGELOG.md).

## Licença

Distribuído sob a [licença MIT](LICENSE).
