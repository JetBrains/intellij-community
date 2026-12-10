// "Convert to 'value class' together with its class hierarchy" "false"
// LANGUAGE_VERSION: 2.5
// COMPILER_ARGUMENTS: -Xexpect-actual-classes -XXLanguage:+FullValueClasses

// The class behind the typealias is a library class, so the fix cannot convert it
expect abstract class Base()

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val v: Int) : <caret>Base() {
    override fun equals(other: Any?): Boolean = other is Child && other.v == v
    override fun hashCode(): Int = v
    override fun toString(): String = "Child($v)"
}
