// FIX: Convert to collection builder

class `My Holder`(private val k: Int) {
    fun transform(v: Int) = v * k

    fun build() = listOf(1, 2, 3).map(this::transform) <caret>+ 7
}
