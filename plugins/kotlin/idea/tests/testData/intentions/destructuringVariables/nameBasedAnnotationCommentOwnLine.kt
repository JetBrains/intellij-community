// HIGHLIGHT: GENERIC_ERROR_OR_WARNING
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

data class User(val name: String, val age: Int)

fun describe(user: User): String {
    @Suppress("UNUSED_VARIABLE")
    // keep this comment
    val <caret>u = user
    return u.name + u.age
}
