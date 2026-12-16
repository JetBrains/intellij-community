// PROBLEM: none

val size = 100

fun build() = listOf(1, 2, 3).map(size::plus) <caret>+ 0
