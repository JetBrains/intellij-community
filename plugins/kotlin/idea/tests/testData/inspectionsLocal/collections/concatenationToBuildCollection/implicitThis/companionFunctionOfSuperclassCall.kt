// FIX: Convert to collection builder

open class Base {
    companion object {
        fun add(v: Int): Int = v + 100
    }
}

class Derived : Base() {
    fun build() = listOf(1, 2, 3).map { add(it) } <caret>+ 0
}
