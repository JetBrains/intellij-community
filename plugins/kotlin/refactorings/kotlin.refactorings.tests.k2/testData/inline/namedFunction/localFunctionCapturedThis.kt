fun String.test() {
    fun <caret>receiver() = this
    with(42) {
        println(receiver().length)
    }
}
