// PROBLEM: none
// WITH_STDLIB

val src: Sequence<String?> = sequenceOf("hello", null)
val result = src.<caret>map { it }.joinToString(", ")