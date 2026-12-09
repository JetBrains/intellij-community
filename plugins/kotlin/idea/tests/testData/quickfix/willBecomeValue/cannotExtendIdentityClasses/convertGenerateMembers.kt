// "Generate equals(), hashCode() and toString() and convert to 'value class' together with its class hierarchy" "true"
// PRIORITY: LOW
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
@file:OptIn(ExperimentalValueClassesApi::class)

// The fix converts the identity superclass too, and generates the members that Circle inherits from Any
abstract class Shape

@WillBecomeValue
class Circle(val radius: Double) : <caret>Shape()

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$ConvertToValueClassFix
