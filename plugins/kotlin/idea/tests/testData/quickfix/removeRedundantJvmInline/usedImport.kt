// "Remove redundant '@JvmInline' annotation" "true"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
import kotlin.jvm.JvmInline

@<caret>JvmInline
inline value class Color(val rgb: Int)

@JvmInline
value class Name(val text: String)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.RemoveRedundantJvmInlineAnnotationFixFactory$RemoveRedundantJvmInlineAnnotationFix