// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: No extra functions
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses

object Holder {
    <caret>data class Nested(val a: Int, val b: Int)
}
