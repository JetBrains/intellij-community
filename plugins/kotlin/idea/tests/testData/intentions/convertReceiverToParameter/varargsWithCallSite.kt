// AFTER-WARNING: Parameter 'string' is never used
// AFTER-WARNING: Parameter 'x' is never used
fun <caret>String.f(vararg x: Int) {}

fun g() {
    "".f(1, 2, 3)
    "".f(1)
    "".f()
}
