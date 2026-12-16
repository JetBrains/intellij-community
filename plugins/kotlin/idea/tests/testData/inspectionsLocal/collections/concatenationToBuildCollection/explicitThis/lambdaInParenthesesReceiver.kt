// FIX: Convert to collection builder

fun build(): List<Int> = listOf(10, 20).run({ this + 0 <caret>+ 1 })
