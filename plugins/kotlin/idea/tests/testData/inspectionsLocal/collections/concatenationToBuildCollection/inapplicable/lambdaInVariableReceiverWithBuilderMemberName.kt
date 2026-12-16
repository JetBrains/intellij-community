// PROBLEM: none

val build: List<Int>.() -> List<Int> = { map { it + size } <caret>+ 0 }
