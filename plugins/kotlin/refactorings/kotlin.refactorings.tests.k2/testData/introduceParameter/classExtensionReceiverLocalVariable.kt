// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun A.foo(): String {
        <selection>val t = this@A.a + 1</selection>
        return "$t"
    }
}

fun test() {
    A(5)
}
