// "Generate 'toString()'" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
object <caret>Empty

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.WillBecomeValueFixFactories$GenerateMembersFix