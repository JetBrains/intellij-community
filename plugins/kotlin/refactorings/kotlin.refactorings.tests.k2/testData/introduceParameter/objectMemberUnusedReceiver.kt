// WITH_DEFAULT_VALUE: false

class A(val n: Int)

object O {
    fun A.foo(): Int {
        return <selection>n + 1</selection>
    }
}

fun test(a: A) {
    with(O) {
        a.foo()
    }
}
