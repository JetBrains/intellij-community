// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
// The intention removes only ExperimentalValueClassesApi and keeps the other marker
@OptIn(ExperimentalValueClassesApi::class, ExperimentalStdlibApi::class)
@WillBecomeValue
class <caret>Money(val x: Int) {
    override fun equals(other: Any?): Boolean = other is Money && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Money($x)"
}
