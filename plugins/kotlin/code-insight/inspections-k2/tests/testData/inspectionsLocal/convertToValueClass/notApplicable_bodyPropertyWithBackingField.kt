// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

<caret>data class User(val firstName: String, val lastName: String) {
    val fullName: String = "$firstName $lastName"
}
