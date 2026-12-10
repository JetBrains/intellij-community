// "Remove redundant '@JvmInline' annotation" "true"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
/**
 * A color.
 */
@Deprecated("Use RGB")
// the comment stays
@<caret>JvmInline
@Suppress("unused")
internal inline value class Color(val rgb: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.RemoveRedundantJvmInlineAnnotationFixFactory$RemoveRedundantJvmInlineAnnotationFix