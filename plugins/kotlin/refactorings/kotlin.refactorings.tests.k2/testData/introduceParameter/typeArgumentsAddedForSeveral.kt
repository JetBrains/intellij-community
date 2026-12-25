// WITH_DEFAULT_VALUE: false
fun <T> bar(x: T): Int = x.hashCode()

fun <K, V> foo(k: K, v: V): Int {
    return (<selection>bar(v)</selection>) * 2 + k.hashCode()
}

fun test() {
    foo(1, "a")
    foo("a", listOf(1))
}
