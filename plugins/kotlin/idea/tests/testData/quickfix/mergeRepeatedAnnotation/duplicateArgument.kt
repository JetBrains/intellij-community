// "Merge '@OptIn' annotations" "true"
// K2_ERROR: REPEATED_ANNOTATION
@RequiresOptIn
annotation class A

@RequiresOptIn
annotation class B

@RequiresOptIn
annotation class C

@OptIn(A::class, B::class)
<caret>@OptIn(B::class, C::class)
fun f() {}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.MergeRepeatedAnnotationFixFactory$MergeRepeatedAnnotationFix
