// "Add name to argument: 't = 1'" "false"
// COMPILER_ARGUMENTS: -Xcontext-parameters -Xexplicit-context-arguments
// K2_ERROR: CANNOT_INFER_PARAMETER_TYPE
// K2_ERROR: NO_CONTEXT_ARGUMENT
// K2_ERROR: TOO_MANY_ARGUMENTS
// K2_AFTER_ERROR: CANNOT_INFER_PARAMETER_TYPE
// K2_AFTER_ERROR: NO_CONTEXT_ARGUMENT
// K2_AFTER_ERROR: TOO_MANY_ARGUMENTS
// KTIJ-41515: '1' does not match the bound of 'T'
context(t: T)
fun <T : CharSequence> gen() {}

fun test() {
    gen(<caret>1)
}
