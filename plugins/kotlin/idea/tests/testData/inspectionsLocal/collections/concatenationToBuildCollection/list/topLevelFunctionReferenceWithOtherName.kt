// FIX: Convert to collection builder

fun twice(v: Int): Int = v * 2

fun build() = listOf(1, 2, 3).map(::twice) <caret>+ 0
