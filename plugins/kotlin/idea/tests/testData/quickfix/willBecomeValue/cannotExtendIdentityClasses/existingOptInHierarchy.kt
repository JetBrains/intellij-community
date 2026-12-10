// "Add '@WillBecomeValue' annotation to 'Middle' and its superclasses" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES

// Root has no @OptIn and Middle has one, so the fix adds an @OptIn to Root and extends the @OptIn of Middle
abstract class Root

@OptIn(ExperimentalStdlibApi::class)
abstract class Middle : Root() {
    fun hex(): String = 255.toHexString()
}

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val amount: Long) : <caret>Middle() {
    override fun equals(other: Any?): Boolean = other is Child && other.amount == amount
    override fun hashCode(): Int = amount.hashCode()
    override fun toString(): String = "Child($amount)"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$MarkSuperclassesFix
