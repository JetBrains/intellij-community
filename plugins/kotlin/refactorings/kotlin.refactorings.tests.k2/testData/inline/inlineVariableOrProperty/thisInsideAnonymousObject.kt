fun test() = object {
    fun f(): Any {
        val <caret>receiver = this
        return receiver
    }
}
