// "Remove 'value' modifier" "true"
// WITH_STDLIB
// K2_ERROR: SYNCHRONIZED_BLOCK_ON_VALUE_CLASS_OR_PRIMITIVE_ERROR

@JvmInline
value class Holder(val value: String)

fun f() {
    val h1 = Holder("")
    synchronized(<caret>h1) {
    }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
