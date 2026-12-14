// WITH_STDLIB
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

data class User(val name: String, val age: Int)

fun names(users: List<User>): String {
    val out = StringBuilder()
    for (<caret>u: User in users) out.append(u.name + u.age)
    return out.toString()
}
