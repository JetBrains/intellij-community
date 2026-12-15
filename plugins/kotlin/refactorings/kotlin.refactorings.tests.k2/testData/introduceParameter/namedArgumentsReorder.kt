// WITH_DEFAULT_VALUE: false

fun foo(a: Int, b: Int) {
    val p = <selection>42</selection>
}

fun test() {
    foo(b = 3, a = 1)
}
