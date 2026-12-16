// "Remove multi-dollar prefix" "true"
// K2_TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.ConvertFromMultiDollarToRegularStringInspection
// KEEP_ACTIONS_LIST_ORDER
// K2_ACTIONS_LIST: Introduce local variable
// K2_ACTIONS_LIST: Convert to 'buildString' call
// K2_ACTIONS_LIST: Convert to raw string literal
// K2_ACTIONS_LIST: Remove multi-dollar prefix
// K2_ACTIONS_LIST: Iterate over 'String'
// COMPILER_ARGUMENTS: -Xmulti-dollar-interpolation
// The fixes of the two inspections make one item

fun test() {
    <caret>$$"sample text"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.codeInsight.inspections.RemoveInterpolationPrefixFix
