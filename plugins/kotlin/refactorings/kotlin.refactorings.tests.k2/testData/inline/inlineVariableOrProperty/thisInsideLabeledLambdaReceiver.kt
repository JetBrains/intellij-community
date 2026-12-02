fun test() {
    with("outer") outer@ {
        val <caret>receiver = this
        with(42) {
            println(receiver.length)
        }
    }
}
