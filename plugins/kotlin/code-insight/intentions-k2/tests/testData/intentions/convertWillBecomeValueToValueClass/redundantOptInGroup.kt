// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// Only @WillBecomeValue needs the opt-in of the class, so the intention removes it
@[OptIn(ExperimentalValueClassesApi::class)]
@WillBecomeValue
class <caret>Money(val x: Int) {
    override fun equals(other: Any?): Boolean = other is Money && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Money($x)"
}
