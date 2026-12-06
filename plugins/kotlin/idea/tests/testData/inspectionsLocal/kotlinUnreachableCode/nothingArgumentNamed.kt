// FIX: Remove unreachable code
fun f(c: Int, z: Int) {}

fun fail(): Nothing = throw RuntimeException()

fun test() {
    f(c = fail(), <caret>0)
}
