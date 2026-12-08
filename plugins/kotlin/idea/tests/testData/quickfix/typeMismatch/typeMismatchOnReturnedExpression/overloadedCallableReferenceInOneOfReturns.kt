// "Change return type of enclosing function 'b3' to '() -> Int'" "true"
// K2_ERROR: NONE_APPLICABLE
// K2_ERROR: RETURN_TYPE_MISMATCH
fun one(): Int = 1
fun one(x: Int): Int = x

fun b3(b: Boolean): () -> String {
    if (b) return ::one
    return { 4<caret>2 }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix