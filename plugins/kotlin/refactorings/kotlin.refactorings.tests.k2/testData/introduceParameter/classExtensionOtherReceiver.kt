// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun String.foo() = <selection>a + 1</selection>
}

fun test() {
    A(5)
}
