fun test() {
    fun String.<caret>receiver() = this
    with(42) {
        println("outer".receiver())
    }
}
