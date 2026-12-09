// "Convert to 'value class' together with its class hierarchy" "true"
// PRIORITY: LOW
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// The opt-in of Circle is redundant after the conversion
@OptIn(ExperimentalValueClassesApi::class)
sealed class Shape

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Circle(val radius: Double) : <caret>Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.radius == radius
    override fun hashCode(): Int = radius.hashCode()
    override fun toString(): String = "Circle($radius)"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$ConvertToValueClassFix
