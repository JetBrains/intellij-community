data class Point(val x: Int, val y: Int)

fun test(p: Point) {
    @Suppress("UNUSED_VARIABLE")
            (val x, val y) = p
    @Suppress("UNUSED_VARIABLE")
        [val a, val b] = p
    @Suppress("UNUSED_VARIABLE")
    val (c, d) = p
}
