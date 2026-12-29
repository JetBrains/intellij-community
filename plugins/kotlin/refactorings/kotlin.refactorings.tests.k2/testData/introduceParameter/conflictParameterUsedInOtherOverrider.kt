// WITH_DEFAULT_VALUE: false
interface Base {
    fun calculate(a: Int): Int
}

class Derived : Base {
    override fun calculate(a: Int): Int = <selection>a + 1</selection>
}

class Other : Base {
    override fun calculate(a: Int): Int = a * 2
}
