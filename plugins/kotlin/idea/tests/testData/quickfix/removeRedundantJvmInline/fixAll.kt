// "Apply all 'Remove redundant '@JvmInline' annotation' fixes in file" "true"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
import kotlin.jvm.JvmInline

@<caret>JvmInline
inline value class Color(val rgb: Int)

@JvmInline
inline value class Name(val text: String)
// FUS_QUICKFIX_NAME: com.intellij.codeInsight.daemon.impl.actions.FixAllHighlightingProblems