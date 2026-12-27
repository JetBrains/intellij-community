// COMPILER_ARGUMENTS: -Xcontext-parameters
fun helper(): String = "top"
fun log(s: String) = println(s)

fun test() {
    <caret>context("") {
        fun helper(): String = "local"
        log(helper())
    }
    log(helper())
}
