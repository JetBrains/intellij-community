// FIX: Convert to collection builder

fun build() = listOf(1, 2, 3).map { size -> size + 1 } <caret>+ 0
