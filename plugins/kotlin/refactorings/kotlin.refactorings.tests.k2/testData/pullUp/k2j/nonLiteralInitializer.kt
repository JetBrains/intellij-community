class <caret>B: A() {
    // INFO: {"checked": "true"}
    val x = 1
    // INFO: {"checked": "true"}
    val y = compute()
    // INFO: {"checked": "true"}
    val unsigned = 1u
    // INFO: {"checked": "true"}
    val big = 3000000000
    // INFO: {"checked": "true"}
    val lineEscape = "a\u000ab"
    // INFO: {"checked": "true"}
    val hex = 0x10
    // INFO: {"checked": "true"}
    val char = 'c'
    // INFO: {"checked": "true"}
    val escape = "a\tb"

    fun compute() = 3
}