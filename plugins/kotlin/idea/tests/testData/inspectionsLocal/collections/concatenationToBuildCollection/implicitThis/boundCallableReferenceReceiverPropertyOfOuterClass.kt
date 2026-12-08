// FIX: Convert to collection builder

class Outer(val size: Int) {
    inner class Inner {
        fun build() = listOf(1, 2, 3).map(size::plus) <caret>+ 0
    }
}
