abstract class <caret>B: A() {
    // INFO: {"checked": "true"}
    private val p = 1

    // INFO: {"checked": "true"}
    fun f() = p
}