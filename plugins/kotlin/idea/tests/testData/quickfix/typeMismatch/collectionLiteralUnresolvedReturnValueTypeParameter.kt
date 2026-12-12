// "Change return type of enclosing function 'b16' to 'List<T>'" "true"
// K2_ERROR: UNRESOLVED_COLLECTION_LITERAL
// COMPILER_ARGUMENTS: -Xcollection-literals

fun <T> b16(t: T): String {
    return [t<caret>]
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix