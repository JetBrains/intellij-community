// "Add '@WillBecomeValue' annotation to 'Base'" "true"
// LANGUAGE_VERSION: 2.5
// COMPILER_ARGUMENTS: -Xexpect-actual-classes

// The class behind the typealias extends an abstract class, so the fix marks both
expect abstract class Base()

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val v: Int) : <caret>Base() {
    override fun equals(other: Any?): Boolean = other is Child && other.v == v
    override fun hashCode(): Int = v
    override fun toString(): String = "Child($v)"
}
