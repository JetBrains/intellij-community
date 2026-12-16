// "Convert to multi-dollar string" "true"
// K2_TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.CanConvertToMultiDollarStringInspection
// KEEP_ACTIONS_LIST_ORDER
// K2_ACTIONS_LIST: Introduce local variable
// K2_ACTIONS_LIST: Convert to 'buildString' call
// K2_ACTIONS_LIST: Convert to multi-dollar string
// K2_ACTIONS_LIST: Convert to raw string literal
// K2_ACTIONS_LIST: Convert template to concatenated string
// K2_ACTIONS_LIST: Iterate over 'String'
// COMPILER_ARGUMENTS: -Xmulti-dollar-interpolation
// The fix of the inspection and the intention make one item

fun test(bar: Int) {
    "<caret>\$foo ${bar}"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix.ConvertToMultiDollarStringFix
