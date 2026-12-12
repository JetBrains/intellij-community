// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Tri(val a: String, val a1: String, val b: String)

fun test(t: Tri) {
    val a = ""
    (val <caret>b) = t
    println(a + b)
}
