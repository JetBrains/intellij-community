// FIX: Remove unreachable code
fun f(c: Int, z: Int) {}

fun test() {
    f(throw RuntimeException(), <caret>0)
}
