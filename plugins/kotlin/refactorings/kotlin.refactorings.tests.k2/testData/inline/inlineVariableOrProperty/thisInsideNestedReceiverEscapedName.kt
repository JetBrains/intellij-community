fun String.`outer scope`() {
    val <caret>receiver = this
    with(42) {
        println(receiver.length)
    }
}
