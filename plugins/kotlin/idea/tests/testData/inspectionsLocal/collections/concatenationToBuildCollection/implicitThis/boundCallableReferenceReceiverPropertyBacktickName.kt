// FIX: Convert to collection builder

class Sized(val `my size`: Int) {
    fun build() = listOf(1, 2, 3).map(`my size`::plus) <caret>+ 0
}
