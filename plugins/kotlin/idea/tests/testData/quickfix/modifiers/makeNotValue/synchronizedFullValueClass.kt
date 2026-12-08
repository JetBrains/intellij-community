// "Remove 'value' modifier" "true"
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// K2_ERROR: SYNCHRONIZED_BLOCK_ON_VALUE_CLASS_OR_PRIMITIVE_ERROR

value class Holder(val value: String)

fun f(h: Holder) {
    synchronized(<caret>h) {}
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
