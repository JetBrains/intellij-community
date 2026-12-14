// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

interface Named {
    fun name(): String
}

<caret>data class User(val id: Int, val named: Named) : Named by named
