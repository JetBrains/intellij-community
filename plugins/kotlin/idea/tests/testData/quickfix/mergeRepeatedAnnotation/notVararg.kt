// "Merge '@Deprecated' annotations" "false"
// K2_ERROR: REPEATED_ANNOTATION
// K2_AFTER_ERROR: REPEATED_ANNOTATION
@Deprecated("a")
<caret>@Deprecated("b")
fun f() {}
