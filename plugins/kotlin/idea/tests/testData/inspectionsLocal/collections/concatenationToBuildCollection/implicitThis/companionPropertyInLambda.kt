// FIX: Convert to collection builder

class Limits {
    companion object {
        val size = 100
    }

    fun build() = listOf(1, 2, 3).map { it + size } <caret>+ 0
}
