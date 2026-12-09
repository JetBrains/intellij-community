// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@ExperimentalValueClassesApi
fun experimentalApi(): Int = 0

// The class calls another API with the marker, so the intention keeps the opt-in
@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class <caret>Money(val x: Int) {
    override fun equals(other: Any?): Boolean = other is Money && other.x == x
    override fun hashCode(): Int = x + experimentalApi()
    override fun toString(): String = "Money($x)"
}
