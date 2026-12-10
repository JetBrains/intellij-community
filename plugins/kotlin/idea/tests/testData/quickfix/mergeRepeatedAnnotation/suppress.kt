// "Merge '@Suppress' annotations" "true"
// K2_ERROR: REPEATED_ANNOTATION
@Suppress("UNUSED_PARAMETER") <caret>@Suppress("UNUSED_VARIABLE")
fun f(p: Int) {
    val x = 1
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.MergeRepeatedAnnotationFixFactory$MergeRepeatedAnnotationFix
