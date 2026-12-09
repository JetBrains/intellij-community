class <caret>B: A() {
    // INFO: {"checked": "true"}
    val l: Long? = 1
    // INFO: {"checked": "true"}
    val m: Long? = 2L
    // INFO: {"checked": "true"}
    val n: Long = 3
}