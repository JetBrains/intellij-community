// "Remove 'value' modifier" "true"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

/**
 * Holds a value.
 */
@Suppress("unused") // keep
@JvmInline
internal value class Holder(val value: String)

internal fun f(h1: Holder, h2: Holder?) = h1 <caret>=== h2
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.IdentityOperationOnValueClassFixFactories$RemoveValueModifierFix
