// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Pair2(val a: String, val a1: String)

fun test(t: Pair2) {
    (val <caret>a1 = a) = t
    println(a1)
}
