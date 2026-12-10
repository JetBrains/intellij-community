// WITH_STDLIB

val src: List<String?> = listOf("hello", null)
val result = src.<caret>map { it ?: "" }.joinToString(", ")