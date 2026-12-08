// COMPILER_ARGUMENTS: -Xcontext-parameters
fun foo(f: context(String) (Int) -> Unit) {
    f.invoke(<caret>"", 1)
}
