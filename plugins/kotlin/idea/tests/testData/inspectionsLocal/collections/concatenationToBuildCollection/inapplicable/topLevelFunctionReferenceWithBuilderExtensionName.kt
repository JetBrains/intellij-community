// PROBLEM: none

fun elementAt(v: Int): Int = v + 100

fun build() = listOf(1, 2, 3).map(::elementAt) <caret>+ 0
