// FIX: Convert to collection builder

fun transform(v: Int) = v + 1

fun digits(v: Int) = listOf(v, v)

fun main() {
    val list = listOf(1, 1, 2, 3, 5, 8)
    val a = list.map(::transform) +<caret> list.flatMap(::digits) + list.map(transform = ::transform) + 42
}
