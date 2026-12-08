// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Holder(val value: String)

fun f(any: Any, h: Holder) = any <caret>=== h
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
