// AFTER-WARNING: Parameter 'string' is never used
// AFTER-WARNING: Parameter 'x' is never used
fun <caret>String.f(vararg x: Int) {}

fun g(array: IntArray) {
    "".f(*array, 4, *array)
}
