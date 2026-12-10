// "Merge '@Suppress' annotations" "true"
// K2_ERROR: REPEATED_ANNOTATION
class Foo {
    @Suppress("A") @get:Suppress("B") <caret>@get:Suppress("C")
    val x: Int = 1
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.MergeRepeatedAnnotationFixFactory$MergeRepeatedAnnotationFix
