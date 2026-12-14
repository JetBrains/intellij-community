// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax

abstract class Base

<caret>data class User(val firstName: String, val lastName: String) : Base()
