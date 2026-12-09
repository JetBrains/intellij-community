// "Generate equals(), hashCode() and toString()" "false"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_AFTER_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_AFTER_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
@file:OptIn(ExperimentalValueClassesApi::class)

// toString is declared, so only equals and hashCode are missing
@WillBecomeValue
class <caret>Money(val amount: Long, val currency: String) {
    override fun toString(): String = "$amount $currency"
}
