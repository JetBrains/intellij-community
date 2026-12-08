// "Remove 'value' modifier" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

value object Empty

fun f(any: Any) = any <caret>=== Empty
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
