// WITH_DEFAULT_VALUE: false

class A(val n: Int)

fun A.foo(): Int {
    return <selection>n + 1</selection>
}

fun test(a: A) {
    val f = A::foo
    a.foo()
}
