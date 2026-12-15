// PROBLEM: Data class can be converted to value class
// FIX: Convert to value class
// CHOSEN_OPTION: No extra functions
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
// LANGUAGE_VERSION: 2.5
// KTIJ-41576: the class still needs 'ExperimentalStdlibApi', so '@OptIn' keeps it

@OptIn(ExperimentalValueClassesApi::class, ExperimentalStdlibApi::class)
@WillBecomeValue
<caret>data class Rgb(val r: Int, val g: Int, val b: Int) {
    fun hex(): String = r.toHexString()
}
