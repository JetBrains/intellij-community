// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun A.foo(): Int {
        return <selection>this.a + 1</selection>
    }
}

fun test() {
    A(5)
}
