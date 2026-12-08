// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses

class Holder {
    init {
        <caret>data class Local(val a: Int, val b: Int)
        println(Local(1, 2))
    }
}
