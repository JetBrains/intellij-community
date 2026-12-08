// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// WITH_STDLIB
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Holder(val value: String)

fun f(list: List<Holder>, h: Holder) = list.any { it <caret>=== h }
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
