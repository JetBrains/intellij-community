// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: Generate 'copy' and 'componentN' functions
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

<caret>data class Session(internal val user: String, public val id: Int, protected val token: String)
