// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses

val factory = {
    <caret>data class Local(val a: Int, val b: Int)
    Local(1, 2).toString()
}
