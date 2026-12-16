// FIX: Convert to collection builder

fun test(): List<Int> {
    val o = object {
        val limit = 100
        fun build() = listOf(1, 2, 3).map { it + limit } <caret>+ 0
    }
    return o.build()
}
