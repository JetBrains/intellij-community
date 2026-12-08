// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class UserX(val firstName: String, val lastName: String)

fun test(ux: UserX) {
    (/* c1 */ val <caret>ln = lastName /* c2 */) = ux // c3
    println(ln)
}
