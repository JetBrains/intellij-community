// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// K2_ERROR:

@JvmInline
value class Box<T>(val t: T)

fun f(a: Box<Int>, b: Box<String>) = a <caret>=== b
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
