// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: Generate 'componentN' function
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
// KTIJ-41583: an explicit call in the class needs the private 'component2'

<caret>data class Session(val user: String, private val token: String) {
    fun secret(): String = component2()
}
