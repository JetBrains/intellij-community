// FIX: Remove unreachable code
fun f(c: Int, z: Int) {}

fun test() {
    f(error("boom"), <caret>0)
}
