// FIX: Remove unreachable code
fun f(a: Int, b: Int, c: Int) {}

fun fail(): Nothing = throw RuntimeException()

fun g(): Int = 1

fun test(x: Int) {
    f(g(), fail(), <caret>x)
}
