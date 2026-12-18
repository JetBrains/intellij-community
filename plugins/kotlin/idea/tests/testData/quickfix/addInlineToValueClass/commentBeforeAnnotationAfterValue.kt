// "Add 'inline' modifier" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
<caret>value /* c */ @Suppress("c") class Cm(val points: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.AddInlineModifierToValueClassFix
