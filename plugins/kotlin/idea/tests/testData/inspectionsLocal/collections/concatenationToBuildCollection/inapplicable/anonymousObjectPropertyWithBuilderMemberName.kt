// PROBLEM: none

fun test(): List<Int> {
    val o = object {
        val size = 100
        fun build() = listOf(1, 2, 3).map { it + size } <caret>+ 0
    }
    return o.build()
}
