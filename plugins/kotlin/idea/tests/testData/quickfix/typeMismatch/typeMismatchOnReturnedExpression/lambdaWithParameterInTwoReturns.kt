// "Change return type of enclosing function 'b3' to '(Int) -> Int'" "true"
// K2_ERROR: RETURN_TYPE_MISMATCH
// K2_ERROR: RETURN_TYPE_MISMATCH
fun b3(b: Boolean): (Int) -> String {
    if (b) return { it + 1 }
    return { it * <caret>2 }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix