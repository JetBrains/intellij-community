// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun A.foo() = <selection>this@A.a + 1</selection>

    fun f() = this@A.a + 1
}

fun test() {
    A(5)
}
