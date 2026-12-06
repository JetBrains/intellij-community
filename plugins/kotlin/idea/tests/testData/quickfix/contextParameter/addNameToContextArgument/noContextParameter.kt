// "Add name to argument: 'b = 2'" "false"
// DISABLE_K2_ERRORS
fun foo(a: Int) {}

fun test() {
    foo(1, <caret>2)
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddNameToArgumentFixFactory$AddNameToArgumentFix
