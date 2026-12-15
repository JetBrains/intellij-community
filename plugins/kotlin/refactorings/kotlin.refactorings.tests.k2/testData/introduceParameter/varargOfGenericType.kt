// WITH_DEFAULT_VALUE: false
fun <T> bar(x: Array<out T>): Int = x.size

fun <T> foo(vararg a: T): Int {
    return (<selection>bar(a)</selection>) * 2
}

fun test() {
    foo(1, 2)
}
