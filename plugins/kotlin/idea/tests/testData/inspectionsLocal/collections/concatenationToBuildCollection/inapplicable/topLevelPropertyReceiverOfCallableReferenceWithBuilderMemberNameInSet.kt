// PROBLEM: none

val size = 100

fun build() = setOf(1, 2, 3).map(size::plus).toSet() <caret>+ 0
