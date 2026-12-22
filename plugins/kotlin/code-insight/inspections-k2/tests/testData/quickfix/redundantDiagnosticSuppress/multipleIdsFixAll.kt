// "Fix all 'Redundant diagnostic suppression' problems in file" "true"
// TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinRedundantDiagnosticSuppressInspection
// FUS_QUICKFIX_NAME: com.intellij.codeInspection.actions.CleanupInspectionIntention

@Suppress("<caret>DEPRECATION", "UNUSED_VARIABLE")
fun test() = 1
