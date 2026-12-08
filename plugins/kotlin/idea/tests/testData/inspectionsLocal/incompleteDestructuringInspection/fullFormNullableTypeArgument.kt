// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Pair2<T>(val a: T, val b: T)

fun test() {
    (val <caret>x: String? = a) = Pair2<String?>(null, "")
    println(x)
}
