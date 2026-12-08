// "Remove 'value' modifier" "true"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

value class Holder(val value: String, val count: Int)

fun f(h1: Holder, h2: Holder) = h1 <caret>!== h2
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
