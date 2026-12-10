// PROBLEM: none
// WITH_STDLIB

val src: List<String?> = listOf("hello", "there", null)
val result = src.<caret>map { it }.joinToString(", ")