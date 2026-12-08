// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Box<T>(val first: T, val second: T)

fun test() {
    val (<caret>second: Int) = Box(1, 2)
    println(second)
}
