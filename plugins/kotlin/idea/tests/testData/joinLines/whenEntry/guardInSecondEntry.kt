// KTIJ-41608: a comma cannot join a guard with other conditions
fun check(x: Any): String =
    when (x) {
        <caret>is Int -> "e"
        is String if x.isEmpty() -> "e"
        else -> "o"
    }
