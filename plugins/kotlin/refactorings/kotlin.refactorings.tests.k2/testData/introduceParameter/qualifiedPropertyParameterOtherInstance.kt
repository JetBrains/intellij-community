lateinit var other: A

// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun f() = <selection>other.a + a</selection>
}

fun test() {
    A(5)
}
