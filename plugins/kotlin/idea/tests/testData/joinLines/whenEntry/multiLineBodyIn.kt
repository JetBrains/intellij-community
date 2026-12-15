// KTIJ-41607: the entry before the line end has a multi-line body
fun label(x: Int): String =
    when (x) {
        0 -> listOf("0")
            .first() + "0"<caret>
        in 1..9 -> "digit"
        else -> "other"
    }
