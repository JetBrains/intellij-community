// IS_APPLICABLE: false
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5

// A data class cannot become a value class, because 'value' and 'data' are incompatible
@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
data <caret>class Point(val x: Int, val y: Int)
