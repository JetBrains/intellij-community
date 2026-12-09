// "Generate 'equals()'" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
@file:OptIn(ExperimentalValueClassesApi::class)

// Only equals is inherited from Any, so the fix generates only equals
@WillBecomeValue
class <caret>Money(val amount: Long, val currency: String) {
    override fun hashCode(): Int = amount.hashCode()
    override fun toString(): String = "$amount $currency"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$GenerateMembersFix