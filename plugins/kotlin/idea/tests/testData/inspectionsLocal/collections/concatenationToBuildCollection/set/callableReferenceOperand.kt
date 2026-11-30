// FIX: Convert to collection builder

fun transform(v: Int) = v + 1

fun digits(v: Int) = listOf(v, v)

fun main() {
    val list = listOf(1, 2)
    val a = setOf(1, 2) +<caret> list.map(::transform) + list.flatMap(::digits)
}
