// WITH_DEFAULT_VALUE: false

fun f(a: Int): Int {
    if (a > 10) return 0
    return f(<selection>a + 1</selection>)
}

fun test() {
    f(0)
}