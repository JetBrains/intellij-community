// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses

interface Named {
    fun name(): String
}

<caret>data class User(val id: Int, val named: Named) : Named by named
