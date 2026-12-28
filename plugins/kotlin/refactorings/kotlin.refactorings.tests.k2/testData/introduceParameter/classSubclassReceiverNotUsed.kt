// TARGET:
// WITH_DEFAULT_VALUE: false
open class A(val a: Int) {
    fun f() = object : A(1) {
        fun g() = <selection>this@A.a + 1</selection>
    }
}

fun test() {
    A(5)
}
