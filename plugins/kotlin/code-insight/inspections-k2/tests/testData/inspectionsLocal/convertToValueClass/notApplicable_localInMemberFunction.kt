// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses

class Holder {
    fun create(): String {
        <caret>data class Local(val a: Int, val b: Int)
        return Local(1, 2).toString()
    }
}
