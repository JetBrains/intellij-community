// COMPILER_ARGUMENTS: -Xcontext-parameters
fun log(s: String) = println(s)

fun test() {
    val x = "outer"
    <caret>context("") {
        val y = "inner"
        log(y)
    }
    log(x)
}
