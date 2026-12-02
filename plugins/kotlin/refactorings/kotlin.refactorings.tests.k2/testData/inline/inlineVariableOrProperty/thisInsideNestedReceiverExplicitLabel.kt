fun String.test() {
    val <caret>outer = this@test
    with(42) {
        println(outer.length)
    }
}
