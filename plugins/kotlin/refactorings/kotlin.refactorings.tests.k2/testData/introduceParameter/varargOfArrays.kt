// WITH_DEFAULT_VALUE: false
fun foo(vararg rows: IntArray): Int {
    return (<selection>rows.size + 1</selection>) * 2
}

fun test() {
    foo(intArrayOf(1), intArrayOf(2, 3))
}
