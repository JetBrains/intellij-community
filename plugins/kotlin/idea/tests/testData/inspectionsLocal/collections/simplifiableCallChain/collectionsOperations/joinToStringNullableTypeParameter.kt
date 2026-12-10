// PROBLEM: none
// WITH_STDLIB

fun <T : CharSequence?> join(src: List<T>): String = src.<caret>map { it }.joinToString()