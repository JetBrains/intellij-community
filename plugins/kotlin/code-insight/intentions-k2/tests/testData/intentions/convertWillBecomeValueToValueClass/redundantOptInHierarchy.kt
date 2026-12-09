// INTENTION_TEXT: "Convert to 'value class' together with its class hierarchy"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// Each class of the hierarchy has its own opt-in, and the intention removes each of them
@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
sealed class Shape

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class <caret>Circle(val x: Int) : Shape() {
    override fun equals(other: Any?): Boolean = other is Circle && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Circle($x)"
}
