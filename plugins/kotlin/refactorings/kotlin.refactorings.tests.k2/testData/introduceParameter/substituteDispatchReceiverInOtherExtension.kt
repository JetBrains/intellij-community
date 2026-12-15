// WITH_DEFAULT_VALUE: false
class B(val a: Int)

class A(val a: Int) {
    fun B.foo(): Int {
        return <selection>this@A.a + 1</selection>
    }

    fun B.bar(): Int {
        return foo()
    }
}
