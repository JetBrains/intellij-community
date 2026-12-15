// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun f(o: A) = <selection>o.a + 1</selection>
}

fun test() {
    A(5)
}