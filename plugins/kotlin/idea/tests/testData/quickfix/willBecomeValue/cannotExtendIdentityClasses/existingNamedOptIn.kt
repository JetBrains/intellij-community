// "Add '@WillBecomeValue' annotation to 'Base'" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES

// KTIJ-41578: the @OptIn of Base has a named argument, so the fix adds the marker to its array
@OptIn(markerClass = [ExperimentalStdlibApi::class])
abstract class Base {
    fun hex(): String = 255.toHexString()
}

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val amount: Long) : <caret>Base() {
    override fun equals(other: Any?): Boolean = other is Child && other.amount == amount
    override fun hashCode(): Int = amount.hashCode()
    override fun toString(): String = "Child($amount)"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$MarkSuperclassesFix
