// "Change return type of enclosing function 'b3' to '() -> Int'" "true"
// K2_ERROR: RETURN_TYPE_MISMATCH
// K2_ERROR: RETURN_TYPE_MISMATCH
// K2_ERROR: RETURN_TYPE_MISMATCH
fun b3(b: Boolean, c: Boolean): () -> String {
    if (b) return l@{
        if (c) return@l 1
        2
    }
    return { 4<caret>2 }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix