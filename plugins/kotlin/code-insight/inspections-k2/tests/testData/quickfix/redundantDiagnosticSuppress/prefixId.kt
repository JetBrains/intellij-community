// "Remove suppression" "true"
// TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinRedundantDiagnosticSuppressInspection
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.inspections.suppress.RemoveRedundantSuppression

@Deprecated("Use replacement", level = DeprecationLevel.ERROR)
fun deprecated() {}

@Suppress("DEPRECATION_ERROR", "<caret>DEPRECATION")
fun test() {
    deprecated()
}
