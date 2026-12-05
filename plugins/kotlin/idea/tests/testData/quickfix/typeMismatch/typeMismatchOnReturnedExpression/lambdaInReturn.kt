// "Change return type of enclosing function 'd2' to '() -> Int'" "true"
// K2_ERROR: RETURN_TYPE_MISMATCH
fun d2(): () -> String {
    return { 4<caret>2 }
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix