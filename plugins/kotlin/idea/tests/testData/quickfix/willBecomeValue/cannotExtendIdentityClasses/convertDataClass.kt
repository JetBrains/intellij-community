// "Convert to 'value class' together with its class hierarchy" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// K2_AFTER_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
@file:OptIn(ExperimentalValueClassesApi::class)

// A data class cannot become a value class, because 'value' and 'data' are incompatible
sealed class Shape

@WillBecomeValue
data class Circle(val radius: Double) : <caret>Shape()
