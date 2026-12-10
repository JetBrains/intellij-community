// "Merge '@OptIn' annotations" "true"
// K2_ERROR: REPEATED_ANNOTATION
@file:OptIn(A::class)
<caret>@file:OptIn(B::class)

@RequiresOptIn
annotation class A

@RequiresOptIn
annotation class B

@RequiresOptIn
annotation class C

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.MergeRepeatedAnnotationFixFactory$MergeRepeatedAnnotationFix
