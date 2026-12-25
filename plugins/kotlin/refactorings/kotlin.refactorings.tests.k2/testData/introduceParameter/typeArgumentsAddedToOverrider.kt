// WITH_DEFAULT_VALUE: false
fun <T> bar(x: T): Int = x.hashCode()

open class A {
    open fun <T> foo(a: T): Int {
        return (<selection>bar(a)</selection>) * 2
    }
}

class B : A() {
    override fun <E> foo(a: E): Int = 1
}

fun test() {
    A().foo(1)
    B().foo(1)
}
