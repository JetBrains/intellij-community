class <caret>B: A() {
    // INFO: {"checked": "true"}
    private val s = "a"

    fun bar() = s + "b"
}