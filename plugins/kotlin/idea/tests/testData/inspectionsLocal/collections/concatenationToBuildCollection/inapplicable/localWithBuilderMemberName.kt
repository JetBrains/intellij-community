// PROBLEM: none

fun build(): List<Int> {
    val size = 100
    return listOf(1, 2, 3).map { it + size } <caret>+ 0
}
