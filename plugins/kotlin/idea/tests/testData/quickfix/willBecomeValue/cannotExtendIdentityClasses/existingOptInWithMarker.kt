// "Add '@WillBecomeValue' annotation to 'Base'" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES

// The @OptIn of Base already has the value classes marker, so the fix keeps it as it is
@OptIn(ExperimentalStdlibApi::class, ExperimentalValueClassesApi::class)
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
