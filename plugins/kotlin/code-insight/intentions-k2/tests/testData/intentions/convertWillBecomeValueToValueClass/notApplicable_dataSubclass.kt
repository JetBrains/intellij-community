// IS_APPLICABLE: false
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

// The subclass is a data class, so the hierarchy cannot become value classes
@WillBecomeValue
sealed class <caret>Shape

@WillBecomeValue
data class Circle(val radius: Double) : Shape()
