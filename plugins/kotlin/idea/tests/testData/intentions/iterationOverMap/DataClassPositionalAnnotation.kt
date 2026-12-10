// PROBLEM: none
// WITH_STDLIB

@Target(AnnotationTarget.LOCAL_VARIABLE, AnnotationTarget.VALUE_PARAMETER)
annotation class Marker

// A positional destructuring parameter cannot have an annotation
data class User(val name: String, val age: Int)

fun names(users: List<User>): String {
    val out = StringBuilder()
    for (@Marker <caret>u in users) out.append(u.name + u.age)
    return out.toString()
}
