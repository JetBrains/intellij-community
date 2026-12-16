// FIX: Convert to collection builder

fun build(): List<Int> = listOf(10, 20).run({ map { it + size } <caret>+ 0 })
