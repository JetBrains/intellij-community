// "Apply all 'Add annotation' fixes in file" "false"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// K2_AFTER_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// K2_AFTER_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
@file:OptIn(ExperimentalValueClassesApi::class)

// Two subclasses of one superclass: Fix All would add the annotation twice
abstract class Shape

@WillBecomeValue
class Circle(val radius: Double) : <caret>Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.radius == radius
    override fun hashCode(): Int = radius.hashCode()
    override fun toString(): String = "Circle($radius)"
}

@WillBecomeValue
class Square(val side: Double) : Shape() {
    override fun equals(other: Any?): Boolean = other is Square && other.side == side
    override fun hashCode(): Int = side.hashCode()
    override fun toString(): String = "Square($side)"
}
