fun test() {
    val <caret>receiver = with("inner") { this }
    with(42) {
        println(receiver)
    }
}
