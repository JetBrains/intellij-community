open class A

class <caret>B: A() {
    // INFO: {"checked": "true"}
    fun foo(): Int = bar() + limit

    companion object {
        // INFO: {"checked": "true"}
        fun bar() = 1

        const val limit = 10
    }
}
