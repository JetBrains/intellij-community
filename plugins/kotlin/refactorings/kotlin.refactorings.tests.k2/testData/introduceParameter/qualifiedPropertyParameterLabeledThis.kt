// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun f() = <selection>this@A.a + 1</selection>
}

fun test() {
    A(5)
}
