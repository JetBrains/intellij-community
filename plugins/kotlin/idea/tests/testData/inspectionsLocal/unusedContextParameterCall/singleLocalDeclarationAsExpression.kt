// COMPILER_ARGUMENTS: -Xcontext-parameters
fun test() {
    val r = <caret>context("") {
        val x = 1
    }
    println(r)
}
