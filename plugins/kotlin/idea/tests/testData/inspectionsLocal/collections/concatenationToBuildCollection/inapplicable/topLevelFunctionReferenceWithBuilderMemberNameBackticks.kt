// PROBLEM: none

fun `add`(v: Int): Int = v + 100

fun build() = listOf(1, 2, 3).map(::`add`) <caret>+ 0
