fun String.test() {
    val <caret>receiver = this
    listOf(42).forEach {
        println(receiver.length)
    }
}
