// "Add 'inline' modifier" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
object Colors {
    // A nested class with a name in backticks
    private <caret>value class `My Color`(val `rgb value`: Int)
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.AddInlineModifierToValueClassFix
