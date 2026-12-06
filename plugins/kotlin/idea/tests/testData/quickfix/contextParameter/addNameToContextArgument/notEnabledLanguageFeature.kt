// "Add name to argument: 's = ""'" "false"
// COMPILER_ARGUMENTS: -Xcontext-parameters
// DISABLE_K2_ERRORS
context(s: String)
fun foo() {}

fun test() {
    foo(<caret>"")
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddNameToArgumentFixFactory$AddNameToArgumentFix
