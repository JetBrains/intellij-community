// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// WITH_STDLIB
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

fun f(a: UInt, b: UInt) = a <caret>=== b
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
