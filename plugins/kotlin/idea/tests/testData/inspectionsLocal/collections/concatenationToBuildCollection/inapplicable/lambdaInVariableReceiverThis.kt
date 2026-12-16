// PROBLEM: none

val build: List<Int>.() -> List<Int> = { this + 0 <caret>+ 1 }
