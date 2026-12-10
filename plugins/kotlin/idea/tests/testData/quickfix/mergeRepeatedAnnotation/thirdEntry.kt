// "Merge '@OptIn' annotations" "true"
// K2_ERROR: REPEATED_ANNOTATION
// K2_ERROR: REPEATED_ANNOTATION
// K2_AFTER_ERROR: REPEATED_ANNOTATION
// SHOULD_BE_AVAILABLE_AFTER_EXECUTION
@RequiresOptIn
annotation class A

@RequiresOptIn
annotation class B

@RequiresOptIn
annotation class C

@OptIn(A::class)
@OptIn(B::class)
<caret>@OptIn(C::class)
fun f() {}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.MergeRepeatedAnnotationFixFactory$MergeRepeatedAnnotationFix
