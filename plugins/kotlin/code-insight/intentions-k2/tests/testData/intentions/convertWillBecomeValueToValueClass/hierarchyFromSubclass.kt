// INTENTION_TEXT: "Convert to 'value class' together with its class hierarchy"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
sealed class Shape

@WillBecomeValue
class <caret>Circle(val x: Int) : Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Circle($x)"
}

@WillBecomeValue
class Square(val x: Int) : Shape() {
    override fun equals(other: Any?): Boolean = other is Square && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Square($x)"
}
