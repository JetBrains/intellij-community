// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun A.foo(): Int {
        return (<selection>this@A.a + a</selection>) / 2
    }

    fun test(other: A) {
        val a = 5
        other.foo()
    }
}
