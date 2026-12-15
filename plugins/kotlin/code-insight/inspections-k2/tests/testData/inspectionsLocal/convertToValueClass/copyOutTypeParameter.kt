// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: Generate 'copy' function
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
// KTIJ-41013: a parameter type with an 'out' type parameter needs '@UnsafeVariance'

<caret>data class Twin<out T : Any>(val left: T, val right: T)
