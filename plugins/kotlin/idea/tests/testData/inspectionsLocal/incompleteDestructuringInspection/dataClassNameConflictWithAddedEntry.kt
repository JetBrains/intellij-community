data class Tri(val b: String, val a: String, val a1: String)

fun test(t: Tri) {
    val a = ""
    val (x)<caret> = t
    println(a + x)
}
