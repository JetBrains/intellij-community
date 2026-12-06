// FIX: Remove unreachable code
fun f(c: Int, z: Int): Int = c + z

fun fail(): Nothing = throw RuntimeException()

fun test() {
    val x = f(fail(), <caret>0)
}
