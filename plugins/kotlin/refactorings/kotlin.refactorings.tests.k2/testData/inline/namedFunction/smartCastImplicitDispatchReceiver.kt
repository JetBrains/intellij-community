open class Base {
    fun <caret>foo() = this is Derived && length > 0
}

class Derived(val length: Int) : Base()

fun test(s: Base) {
    s.foo()
}
