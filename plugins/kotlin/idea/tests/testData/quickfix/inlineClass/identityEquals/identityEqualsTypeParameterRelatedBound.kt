// "Replace '===' with '=='" "true"
// PRIORITY: HIGH
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Name(val value: String) : Comparable<Name> {
    override fun compareTo(other: Name): Int = value.compareTo(other.value)
}

fun <T : Comparable<*>> f(t: T, n: Name) = t <caret>=== n
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$ReplaceIdentityEqualityWithEqualityFix
