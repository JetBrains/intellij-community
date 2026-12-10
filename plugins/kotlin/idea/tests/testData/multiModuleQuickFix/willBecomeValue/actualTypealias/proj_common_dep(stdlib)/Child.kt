// "Add '@WillBecomeValue' annotation to 'Base'" "true"
// LANGUAGE_VERSION: 2.5
// COMPILER_ARGUMENTS: -Xexpect-actual-classes

// The JVM actual of Base is a typealias, so the fix also marks the class behind it
expect abstract class Base()

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val v: Int) : <caret>Base() {
    override fun equals(other: Any?): Boolean = other is Child && other.v == v
    override fun hashCode(): Int = v
    override fun toString(): String = "Child($v)"
}
