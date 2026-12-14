// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

fun localHolder(): String {
    <caret>data class Local(val a: Int, val b: Int)
    return Local(1, 2).toString()
}
