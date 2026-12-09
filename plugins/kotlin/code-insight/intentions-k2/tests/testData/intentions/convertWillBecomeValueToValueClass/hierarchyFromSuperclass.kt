// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
abstract class Base

@WillBecomeValue
abstract class <caret>Shape : Base()

@WillBecomeValue
class Circle(val x: Int) : Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Circle($x)"
}
