// WITH_DEFAULT_VALUE: false

fun f(a: Int): Int {
    return a + <selection>1</selection>
}

fun test() {
    f(f(0))
}