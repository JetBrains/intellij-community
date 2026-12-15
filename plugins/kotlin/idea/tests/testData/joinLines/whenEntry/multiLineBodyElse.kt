// KTIJ-41607: the entry before the line end has a multi-line body
fun label(x: Int): String =
    when (x) {
        1 -> listOf("a")
            .first() + "b"<caret>
        else -> "c"
    }
