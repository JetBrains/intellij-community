data class P(val x: Int, val y: Int)

fun test(p: P) {
    val (y)<caret> = p
    println(y)
}
