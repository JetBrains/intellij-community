// COMPILER_ARGUMENTS: -Xcontext-parameters
context(s: String)
fun foo(f: context(String) (Int) -> Unit) {
    f(<caret>1)
}
