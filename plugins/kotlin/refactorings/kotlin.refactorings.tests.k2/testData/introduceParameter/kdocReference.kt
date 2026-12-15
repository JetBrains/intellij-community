// WITH_DEFAULT_VALUE: false

/**
 * Adds one, see [foo].
 */
fun foo(a: Int): Int {
    return a + <selection>1</selection>
}

fun test() {
    foo(2)
}
