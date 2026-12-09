// "Generate equals() and hashCode()" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_AFTER_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
class <caret>Money(val amount: Long, val currency: String)

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$GenerateMembersFix