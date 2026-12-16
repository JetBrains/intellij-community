// "Add 'inline' modifier" "true"
// K2_TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.ImplicitInlineValueClassMigrationInspection
// KEEP_ACTIONS_LIST_ORDER
// K2_ACTIONS_LIST: Add 'inline' modifier
// K2_ACTIONS_LIST: Change visibility…
// K2_ACTIONS_LIST: Create test
// LANGUAGE_VERSION: 2.5
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
<caret>value class Color(val rgb: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.AddInlineModifierToValueClassFix
