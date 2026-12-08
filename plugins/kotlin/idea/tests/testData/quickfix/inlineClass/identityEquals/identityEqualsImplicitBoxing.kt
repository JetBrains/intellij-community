// "Replace '===' with '=='" "true"
// PRIORITY: HIGH

fun f(a: Int, b: Int?) = a <caret>=== b
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
