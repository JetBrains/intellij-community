// IS_APPLICABLE: false
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

// An identity class cannot extend a value class
@WillBecomeValue
abstract class <caret>Shape

open class Circle(val r: Int) : Shape()
