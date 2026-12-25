// WITH_DEFAULT_VALUE: false
fun <T> bar(x: T): Int = x.hashCode()

fun <T> foo(a: T): Int {
    return (<selection>bar(a)</selection>) * 2
}

fun <E> test(e: E) {
    foo(1)
    foo("a")
    foo(e)
    foo(listOf(1))
}
