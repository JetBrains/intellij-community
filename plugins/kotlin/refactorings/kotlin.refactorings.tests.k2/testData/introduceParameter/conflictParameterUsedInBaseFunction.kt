// WITH_DEFAULT_VALUE: false
open class Base {
    open fun calculate(a: Int): Int = a + 1
}

class Derived : Base() {
    override fun calculate(a: Int): Int = <selection>a + 1</selection>
}

fun test() = Derived().calculate(2)
