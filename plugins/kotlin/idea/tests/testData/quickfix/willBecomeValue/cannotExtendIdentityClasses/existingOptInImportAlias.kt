// "Add '@WillBecomeValue' annotation to 'Base'" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES

// KTIJ-41577: the @OptIn of Base is used through an import alias, so the fix adds the marker to it
import kotlin.OptIn as Opt

@Opt(ExperimentalStdlibApi::class)
abstract class Base {
    fun hex(): String = 255.toHexString()
}

@Opt(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val amount: Long) : <caret>Base() {
    override fun equals(other: Any?): Boolean = other is Child && other.amount == amount
    override fun hashCode(): Int = amount.hashCode()
    override fun toString(): String = "Child($amount)"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$MarkSuperclassesFix
