// PROBLEM: none

fun run(block: () -> Int): Int = block() + 100

fun build() = listOf(1, 2, 3) <caret>+ run { 1 } + 0
