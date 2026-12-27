// COMPILER_ARGUMENTS: -Xcontext-parameters
fun log(s: String) = println(s)

fun test() {
    val x = "outer"
    log(x)
    <caret>context("") {
        val x = "inner"
        log(x)
    }
}
