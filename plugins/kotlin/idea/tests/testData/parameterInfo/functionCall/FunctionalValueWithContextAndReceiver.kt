// COMPILER_ARGUMENTS: -Xcontext-parameters
context(b: Boolean)
fun foo(f: context(Boolean) String.(Int) -> Unit) {
    "".f(<caret>1)
}
