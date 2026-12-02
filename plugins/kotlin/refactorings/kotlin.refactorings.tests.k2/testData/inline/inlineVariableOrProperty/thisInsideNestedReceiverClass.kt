class Owner {
    fun test(other: Owner) {
        val <caret>outer = this
        with(other) {
            println(outer)
        }
    }
}
