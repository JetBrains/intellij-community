// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Box<T>(val first: T, val second: T)

fun test(b: Box<*>) {
    (val <caret>first: Any?) = b
    println(first)
}
