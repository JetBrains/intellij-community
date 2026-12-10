// "Remove redundant '@JvmInline' annotation" "false"
// LANGUAGE_VERSION: 2.4
// WITH_STDLIB
// Before 2.5, 'inline' and 'value' are incompatible modifiers, so the compiler does not report '@JvmInline' as redundant
// K2_ERROR: INCOMPATIBLE_MODIFIERS
// K2_ERROR: INCOMPATIBLE_MODIFIERS
// K2_AFTER_ERROR: INCOMPATIBLE_MODIFIERS
// K2_AFTER_ERROR: INCOMPATIBLE_MODIFIERS
@<caret>JvmInline
inline value class Color(val rgb: Int)