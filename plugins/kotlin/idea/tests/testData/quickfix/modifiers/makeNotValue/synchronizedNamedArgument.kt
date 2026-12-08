// "Remove 'value' modifier" "true"
// WITH_STDLIB
// K2_ERROR: SYNCHRONIZED_BLOCK_ON_VALUE_CLASS_OR_PRIMITIVE_ERROR

@JvmInline
value class Holder(val value: String)

fun f(h: Holder?): Int {
    return synchronized(lock = <caret>h ?: return 0) { 1 }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
