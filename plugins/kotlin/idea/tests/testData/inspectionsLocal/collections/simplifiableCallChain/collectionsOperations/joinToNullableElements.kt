// PROBLEM: none
// WITH_STDLIB

val sb = StringBuilder()
val src: List<String?> = listOf("hello", null)
val result = src.<caret>map { it }.joinTo(sb)