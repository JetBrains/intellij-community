fun String.test() {
    val <caret>outer = this
    with("inner") {
        println(outer.length)
    }
}
