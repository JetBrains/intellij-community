// "Change type of 'p' to '() -> Int'" "true"
// K2_ERROR: RETURN_TYPE_MISMATCH
// K2_ERROR: RETURN_TYPE_MISMATCH
var flag = true

val p: () -> String
    get() {
        if (flag) return { 1 }
        return { 4<caret>2 }
    }
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix