fun test() {
    with("outer") {
        val <caret>receiver = this
        42.run {
            println(receiver.length)
        }
    }
}
