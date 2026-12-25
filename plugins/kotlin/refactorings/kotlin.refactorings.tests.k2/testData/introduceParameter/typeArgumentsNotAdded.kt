// WITH_DEFAULT_VALUE: false
fun <T> bar(x: T): Int = x.hashCode()

fun <T> foo(a: T, rest: List<T>): Int {
    return (<selection>bar(a)</selection>) * 2 + rest.size
}

fun test() {
    foo(1, listOf(2))
}
