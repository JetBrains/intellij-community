data class P<T>(val a: T, val b: T)

fun test(p: P<out Number>) {
    val (a: Number)<caret> = p
    println(a)
}
