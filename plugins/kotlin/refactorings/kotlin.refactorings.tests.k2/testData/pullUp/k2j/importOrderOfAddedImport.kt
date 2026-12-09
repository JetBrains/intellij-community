// WITH_STDLIB
abstract class <caret>B: A() {
    // INFO: {"checked": "true"}
    fun foo(s: String) {}
}