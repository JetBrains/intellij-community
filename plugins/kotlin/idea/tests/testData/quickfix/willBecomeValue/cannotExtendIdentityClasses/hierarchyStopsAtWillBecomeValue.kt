// "Add '@WillBecomeValue' annotation to 'Shape'" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
@file:OptIn(ExperimentalValueClassesApi::class)

// Base is already an allowed supertype, so the fix marks only Shape
@WillBecomeValue
abstract class Base

abstract class Shape : Base()

@WillBecomeValue
class Circle(val radius: Double) : <caret>Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.radius == radius
    override fun hashCode(): Int = radius.hashCode()
    override fun toString(): String = "Circle($radius)"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$MarkSuperclassesFix