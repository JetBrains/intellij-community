open class K {
    open fun foo(a: Int, b: Int): Int = a + b
}

class KSub : K() {
    override fun foo(a: Int, b: Int): Int = a * b
}

internal class KInternalSub : K() {
    override fun foo(a: Int, b: Int): Int = a - b
}

fun test() {
    J().foo(1, 2)
}
