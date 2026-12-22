// "Remove suppression" "true"
// TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinRedundantDiagnosticSuppressInspection
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.inspections.suppress.RemoveRedundantSuppression

@Suppress("DEPRECATION", "<caret>DEPRECATION")
fun test() = 1
