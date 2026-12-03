// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: Generate 'componentN' function
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses

<caret>data class Session(val user: String, private val token: String)
