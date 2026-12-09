// "Apply all 'Add modifier' fixes in file" "true"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
<caret>value class Color(val rgb: Int)

value class Name(val text: String)

// FUS_QUICKFIX_NAME: com.intellij.codeInsight.daemon.impl.actions.FixAllHighlightingProblems
