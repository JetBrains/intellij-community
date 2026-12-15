// KTIJ-41607: the entry before the line end has a multi-line body
fun label(x: Any): String =
    when (x) {
        "a" -> listOf("a")
            .first() + "!"<caret>
        is Int -> "int"
        else -> "other"
    }
