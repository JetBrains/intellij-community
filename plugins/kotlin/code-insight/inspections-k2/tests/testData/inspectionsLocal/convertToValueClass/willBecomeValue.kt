// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: No extra functions
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
// LANGUAGE_VERSION: 2.5
// KTIJ-41576: a value class cannot have '@WillBecomeValue', and only it needs the opt-in

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
<caret>data class Rgb(val r: Int, val g: Int, val b: Int)
