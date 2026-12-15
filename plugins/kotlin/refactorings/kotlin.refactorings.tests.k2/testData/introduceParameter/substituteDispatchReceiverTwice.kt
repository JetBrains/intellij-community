// WITH_DEFAULT_VALUE: false
class B(val b: Int)

class A(val a: Int) {
    fun B.foo(): Int {
        return <selection>this@A.a * this@A.a + b</selection>
    }

    fun B.bar(): Int {
        return foo()
    }

    fun test() {
        B(1).foo()
    }
}
