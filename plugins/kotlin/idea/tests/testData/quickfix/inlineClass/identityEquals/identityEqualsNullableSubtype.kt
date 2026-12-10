// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// K2_ERROR:

fun f(a: Int?, b: Number) = a <caret>=== b
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
