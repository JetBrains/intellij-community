// FIX: Convert to collection builder

fun transform(v: Int) = v + 1
fun transformIndexed(i: Int, v: Int) = i + v
fun nullable(v: Int): Int? = v
fun isOdd(v: Int) = v % 2 == 1

fun main() {
    val list = listOf(1, 2)
    val f: (Int) -> Int = { it * 2 }
    val a = list.mapNotNull(::nullable) +<caret>
            list.mapIndexed(::transformIndexed) +
            list.filter(::isOdd) +
            list.filterNot(::isOdd) +
            list.map({ it + 1 }) +
            list.map(f) +
            list.map<Int, Int>(::transform) +
            list.map(/* comment */ ::transform) +
            list.map(::transform,) +
            list.map(
                ::transform
            )
}
