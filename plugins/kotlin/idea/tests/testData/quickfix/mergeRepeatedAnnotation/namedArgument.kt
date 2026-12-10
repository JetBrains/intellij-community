// "Merge '@OptIn' annotations" "false"
// K2_ERROR: REPEATED_ANNOTATION
// K2_AFTER_ERROR: REPEATED_ANNOTATION
@RequiresOptIn
annotation class A

@RequiresOptIn
annotation class B

@RequiresOptIn
annotation class C

@OptIn(A::class)
<caret>@OptIn(markerClass = [B::class])
fun f() {}
