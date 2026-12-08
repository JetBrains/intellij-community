// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class UserX(val firstName: String, val lastName: String)

fun test(ux: UserX) {
    (val <caret>ln: String = lastName) = ux
    println(ln)
}
