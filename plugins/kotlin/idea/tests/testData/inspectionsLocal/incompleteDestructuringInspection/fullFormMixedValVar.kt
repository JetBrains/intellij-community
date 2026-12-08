// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Triple3(val a: String, val b: String, val c: String)

fun test(t: Triple3) {
    (val <caret>a, var b) = t
    b = a
    println(b)
}
