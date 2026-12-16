// FIX: Convert to collection builder
package test

class Limits {
    companion object Values {
        val size = 100
    }

    fun build() = listOf(1, 2, 3).map(size::plus) <caret>+ 0
}
