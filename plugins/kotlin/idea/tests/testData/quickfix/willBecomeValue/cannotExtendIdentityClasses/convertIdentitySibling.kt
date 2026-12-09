// "Convert to 'value class' together with its class hierarchy" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// K2_AFTER_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
@file:OptIn(ExperimentalValueClassesApi::class)

// Square has no @WillBecomeValue, so Shape must stay an identity class
abstract class Shape

class Square : Shape()

@WillBecomeValue
class Circle(val radius: Double) : <caret>Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.radius == radius
    override fun hashCode(): Int = radius.hashCode()
    override fun toString(): String = "Circle($radius)"
}
