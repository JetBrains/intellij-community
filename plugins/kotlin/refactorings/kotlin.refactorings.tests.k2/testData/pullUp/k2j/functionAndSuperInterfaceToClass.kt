// INFO: {"checked": "true"}
interface X

abstract class <caret>B: A(), X {
    // INFO: {"checked": "true"}
    fun foo(n: Int): Boolean = n > 0
}
