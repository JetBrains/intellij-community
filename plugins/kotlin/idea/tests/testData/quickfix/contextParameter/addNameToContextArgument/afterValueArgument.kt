// "Add name to argument: 'log = Logger("t")'" "true"
// COMPILER_ARGUMENTS: -Xcontext-parameters -Xexplicit-context-arguments
// K2_ERROR: NO_CONTEXT_ARGUMENT
// K2_ERROR: TOO_MANY_ARGUMENTS
class Logger(val tag: String)

context(log: Logger)
fun process(data: String) {}

fun test() {
    process("data", <caret>Logger("t"))
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddNameToArgumentFixFactory$AddNameToArgumentFix
