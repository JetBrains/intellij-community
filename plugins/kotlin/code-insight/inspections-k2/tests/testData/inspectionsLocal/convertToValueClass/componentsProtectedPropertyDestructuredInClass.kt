// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: Generate 'componentN' function
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
// KTIJ-41583: a destructuring declaration in the class needs 'component2' of the protected property

<caret>data class Session(val user: String, protected val token: String) {
    fun both(): String {
        val [u, t] = this
        return u + t
    }
}
