// PROBLEM: [CONTEXT_PARAMETER_WITHOUT_NAME]
// HIGHLIGHT: ERROR
// COMPILER_ARGUMENTS: -Xcontext-parameters
// K2_ERROR: CONTEXT_PARAMETER_WITHOUT_NAME
// A context parameter without a name is not reported as unused: it has only the compiler error and its fix
context(<caret>String)
fun test() {
    println("nothing")
}