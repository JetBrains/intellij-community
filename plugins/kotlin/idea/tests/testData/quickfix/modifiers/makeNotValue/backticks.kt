// "Remove 'value' modifier" "true"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class `Cash Holder`(val value: String)

fun f(h1: `Cash Holder`, h2: `Cash Holder`) = h1 <caret>=== h2
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
