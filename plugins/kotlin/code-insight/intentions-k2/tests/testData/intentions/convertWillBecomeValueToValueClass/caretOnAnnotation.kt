// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

@Will<caret>BecomeValue
class Money(val x: Int) {
    override fun equals(other: Any?): Boolean = other is Money && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Money($x)"
}
