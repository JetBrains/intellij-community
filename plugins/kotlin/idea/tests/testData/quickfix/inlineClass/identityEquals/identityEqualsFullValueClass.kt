// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

value class Holder(val value: String)

fun f() {
    val h1 = Holder("")
    val h2 = Holder("")
    val b = h1 <caret>=== h2
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
