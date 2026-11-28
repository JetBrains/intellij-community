// "Change type of 'x' to 'List<String>'" "true"
// K2_ERROR: UNRESOLVED_COLLECTION_LITERAL
// COMPILER_ARGUMENTS: -Xcollection-literals

val x: String
    get() = [""<caret>]

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix
