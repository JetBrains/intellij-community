// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

val factory = {
    <caret>data class Local(val a: Int, val b: Int)
    Local(1, 2).toString()
}
