// KTIJ-41608: a comma cannot join a guard with other conditions
fun check(x: Any): String =
    when (x) {
        <caret>is String if x.isEmpty() -> "e"
        is Int -> "e"
        else -> "o"
    }
