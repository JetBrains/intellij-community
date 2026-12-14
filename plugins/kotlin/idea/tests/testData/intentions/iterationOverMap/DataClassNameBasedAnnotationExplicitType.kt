// WITH_STDLIB
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

@Target(AnnotationTarget.LOCAL_VARIABLE, AnnotationTarget.VALUE_PARAMETER)
annotation class Marker

data class User(val name: String, val age: Int)

fun names(users: List<User>): String {
    val out = StringBuilder()
    for (@Marker <caret>u: User in users) out.append(u.name + u.age)
    return out.toString()
}
