// WITH_DEFAULT_VALUE: false

fun foo(a: Int, b: Int, c: Int) {
    val p = <selection>b + 1</selection>
}

fun test() {
    foo(
        1, // one
        2,
        3
    )
}