// WITH_DEFAULT_VALUE: false

fun foo(a: Int): Int {
    return a + <selection>1</selection>
}

fun test() {
    val f = ::foo
    foo(2)
}
