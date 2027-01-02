package exemplo

data class Produto(val nome: String, val preco: Double, val quantidade: Int) {
    val total: Double
        get() = preco * quantidade
}

class Carrinho(private val cliente: String) {
    private val itens = mutableListOf<Produto>()

    fun adicionar(produto: Produto) {
        require(produto.quantidade > 0) { "Quantidade inválida: ${produto.nome}" }
        itens.add(produto)
    }

    fun fechar(desconto: Double): Double {
        var soma = 0.0
        itens.forEach { item ->
            soma += item.total
        }
        val final = soma * (1 - desconto)
        println("$cliente: ${itens.size} itens, total R$ $final")
        return final
    }
}
