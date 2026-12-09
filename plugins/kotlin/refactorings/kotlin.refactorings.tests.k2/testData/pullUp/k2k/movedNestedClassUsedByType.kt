open class A

class <caret>B: A() {
    // INFO: {"checked": "true"}
    class Nested

    // INFO: {"checked": "true"}
    fun foo(n: Nested): Nested = n
}
