data class P<T>(val a: T, val b: T)

fun test(p: P<*>) {
    val (a: Any?)<caret> = p
    println(a)
}
