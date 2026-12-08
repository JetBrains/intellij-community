// "Change return type of enclosing function 'b3' to '() -> Int?'" "true"
// K2_ERROR: NULL_FOR_NONNULL_TYPE
// K2_ERROR: RETURN_TYPE_MISMATCH
fun b3(b: Boolean): () -> String {
    if (b) return { null }
    return { 4<caret>2 }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix