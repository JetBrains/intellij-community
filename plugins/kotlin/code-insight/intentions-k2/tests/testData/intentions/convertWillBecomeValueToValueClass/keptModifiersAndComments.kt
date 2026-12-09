// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

// The comment, the other annotation and the visibility stay
@Suppress("unused")
@WillBecomeValue // the marker
internal class <caret>Money(val x: Int) {
    override fun equals(other: Any?): Boolean = other is Money && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "Money($x)"
}
