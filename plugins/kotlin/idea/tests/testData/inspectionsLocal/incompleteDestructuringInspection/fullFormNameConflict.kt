// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class UserX(val firstName: String, val lastName: String)

fun test(ux: UserX, firstName: String) {
    (val <caret>ln = lastName) = ux
    println(ln + firstName)
}
