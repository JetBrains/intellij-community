// WITH_DEFAULT_VALUE: false

import a.*

fun test(n: Int): Int {
    val f = <selection>Foo()</selection>
    return n
}

fun bar() {
    test(1)
}
