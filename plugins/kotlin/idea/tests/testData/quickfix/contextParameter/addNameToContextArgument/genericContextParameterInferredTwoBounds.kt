// "Add name to argument: 't = ""'" "true"
// COMPILER_ARGUMENTS: -Xcontext-parameters -Xexplicit-context-arguments
// K2_ERROR: CANNOT_INFER_PARAMETER_TYPE
// K2_ERROR: NO_CONTEXT_ARGUMENT
// K2_ERROR: TOO_MANY_ARGUMENTS
// KTIJ-41515: the argument matches both bounds of 'T'
context(t: T)
fun <T> gen() where T : CharSequence, T : Comparable<T> {}

fun test() {
    gen(<caret>"")
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddNameToArgumentFixFactory$AddNameToArgumentFix
