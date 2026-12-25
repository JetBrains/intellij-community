// WITH_DEFAULT_VALUE: false
fun <T> bar(x: T): Int = x.hashCode()

fun <T> T.foo(): Int {
    return (<selection>bar(this)</selection>) * 2
}

fun test() {
    "a".foo()
}
