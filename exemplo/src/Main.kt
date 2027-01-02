package exemplo

fun main() {
    val estoque = mapOf("Teclado" to 250.0, "Mouse" to 120.0, "Cabo" to 30.0)
    val carrinho = Carrinho("Ana")

    var quantidade = 1
    for ((nome, preco) in estoque) {
        val produto = Produto(nome, preco, quantidade)
        carrinho.adicionar(produto)
        quantidade++
    }

    val total = carrinho.fechar(desconto = 0.1)
    println(if (total > 500) "Frete grátis" else "Frete: R$ 20.0")
}
