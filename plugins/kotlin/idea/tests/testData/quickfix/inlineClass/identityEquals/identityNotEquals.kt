// "Replace '!==' with '!='" "true"
// PRIORITY: HIGH
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Holder(val value: String)

fun f(h1: Holder, h2: Holder) {
    if (h1 <caret>!== h2) println()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
