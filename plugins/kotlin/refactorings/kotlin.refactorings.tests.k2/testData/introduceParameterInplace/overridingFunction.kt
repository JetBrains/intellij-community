open class Base {
    open fun foo(a: Int): Int = a
}

class Derived : Base() {
    override fun foo(a: Int): Int = a + <selection>1</selection>
}

fun bar(b: Base) = b.foo(2)
