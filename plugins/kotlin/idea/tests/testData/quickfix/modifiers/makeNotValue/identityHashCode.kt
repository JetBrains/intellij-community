// "Remove 'value' modifier" "true"
// WITH_STDLIB

@JvmInline
value class Holder(val value: String)

fun f(h: Holder) = System.identityHashCode(<caret>h)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
