// WITH_DEFAULT_VALUE: false
fun <T> bar(x: T): Int = x.hashCode()

class A<T> {
    constructor(a: T) {
        val x = (<selection>bar(a)</selection>) * 2
    }
}

fun test() {
    A(1)
}
