data class P<T>(val a: T, val b: T)

fun test() {
    val (a: Int)<caret> = P(1, 2)
    println(a)
}
