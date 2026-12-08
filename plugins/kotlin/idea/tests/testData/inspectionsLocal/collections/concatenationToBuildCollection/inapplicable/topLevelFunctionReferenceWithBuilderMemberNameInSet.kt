// PROBLEM: none

fun add(v: Int): Int = v + 100

fun build() = setOf(1, 2, 3).map(::add).toSet() <caret>+ 0
