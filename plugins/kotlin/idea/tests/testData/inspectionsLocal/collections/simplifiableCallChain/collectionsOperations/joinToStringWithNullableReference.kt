// PROBLEM: none
// WITH_STDLIB

fun nullableText(i: Int): String? = if (i > 0) "$i" else null

val result = listOf(1, 0).<caret>map(::nullableText).joinToString()