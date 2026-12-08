// FIX: Convert to collection builder

class `My Sized`(val size: Int) {
    fun build() = listOf(1, 2, 3).map(size::plus) <caret>+ 0
}
