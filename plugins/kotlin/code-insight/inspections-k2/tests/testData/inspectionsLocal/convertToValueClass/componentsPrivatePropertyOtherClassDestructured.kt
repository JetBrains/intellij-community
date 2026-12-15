// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: Generate 'componentN' function
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
// KTIJ-41583: a destructuring declaration of another class does not need 'component2' of 'Session'

<caret>data class Session(val user: String, private val token: String)

data class Other(val a: String, val b: String)

fun use(other: Other): String {
    val [x, y] = other
    return x + y
}
