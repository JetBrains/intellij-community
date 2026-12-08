// "Apply all 'Replace identity equality with equality' fixes in file" "true"
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS

@JvmInline
value class Holder(val value: String)

fun f(h1: Holder, h2: Holder) = h1 <caret>=== h2 || h1 !== h2
// FUS_QUICKFIX_NAME: com.intellij.codeInsight.daemon.impl.actions.FixAllHighlightingProblems
