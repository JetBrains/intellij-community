// "Remove redundant '@JvmInline' annotation" "true"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
@file:OptIn(ExperimentalStdlibApi::class)

@JvmExposeBoxed
@<caret>JvmInline
inline value class Color(val rgb: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.RemoveRedundantJvmInlineAnnotationFixFactory$RemoveRedundantJvmInlineAnnotationFix