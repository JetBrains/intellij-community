// "Change return type of enclosing function 'b1' to 'List<String>'" "false"
// K2_ERROR: UNRESOLVED_COLLECTION_LITERAL
// COMPILER_ARGUMENTS: -Xcollection-literals
// K2_AFTER_ERROR: UNRESOLVED_COLLECTION_LITERAL

fun b1(flag: Boolean): String = if (flag) [""<caret>] else ""

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ChangeTypeQuickFixFactories$UpdateTypeQuickFix
