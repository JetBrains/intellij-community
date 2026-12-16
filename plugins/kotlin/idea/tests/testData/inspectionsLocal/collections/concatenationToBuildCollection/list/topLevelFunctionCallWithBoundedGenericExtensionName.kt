// FIX: Convert to collection builder

fun <T : Comparable<T>> T.bump(v: Int): Int = v + 1

fun bump(v: Int): Int = v + 100

fun build() = listOf(1, 2, 3).map { bump(it) } <caret>+ 0
