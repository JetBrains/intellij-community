// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
class `My <caret>Money`(val x: Int) {
    override fun equals(other: Any?): Boolean = other is `My Money` && other.x == x
    override fun hashCode(): Int = x
    override fun toString(): String = "`My Money`($x)"
}
