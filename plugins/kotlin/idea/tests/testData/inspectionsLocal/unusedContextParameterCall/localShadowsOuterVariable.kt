// COMPILER_ARGUMENTS: -Xcontext-parameters
fun log(s: String) = println(s)

fun d2(): String {
    val x = "outer"
    run {
        <caret>context("") {
            val x = "inner"
            log("d2 body $x")
        }
        return "d2 $x"
    }
}
