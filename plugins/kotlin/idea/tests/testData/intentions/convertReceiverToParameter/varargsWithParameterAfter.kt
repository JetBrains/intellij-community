// AFTER-WARNING: Parameter 'n' is never used
// AFTER-WARNING: Parameter 'string' is never used
// AFTER-WARNING: Parameter 'x' is never used
// AFTER-WARNING: Parameter 'y' is never used
fun <caret>String.f(n: Int, vararg x: Int, y: String) {}

fun g() {
    "".f(0, 1, 2, y = "a")
}
