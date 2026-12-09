class <caret>B: A() {
    // INFO: {"checked": "true"}
    val a = 1
    // INFO: {"checked": "true"}
    val b = -2
    // INFO: {"checked": "true"}
    val c = 3L
    // INFO: {"checked": "true"}
    val d = 1.5
    // INFO: {"checked": "true"}
    val e = 2.5f
    // INFO: {"checked": "true"}
    val f = true
    // INFO: {"checked": "true"}
    val g = "a b"
    // INFO: {"checked": "true"}
    val h = 123_456_789
}