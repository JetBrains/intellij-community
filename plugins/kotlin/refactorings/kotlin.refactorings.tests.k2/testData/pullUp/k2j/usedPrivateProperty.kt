class <caret>B: A() {
    // INFO: {"checked": "true"}
    private val x = 1

    fun bar() = x + 1
}