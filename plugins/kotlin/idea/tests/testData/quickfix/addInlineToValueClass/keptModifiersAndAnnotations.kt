// "Add 'inline' modifier" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
/** The identifier of a user. */
@Suppress("unused")
internal /* kind */ <caret>value class UserId<T : Any>(val value: T) {
    fun isEmpty(): Boolean = value.toString().isEmpty()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.AddInlineModifierToValueClassFix
