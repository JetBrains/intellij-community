fun foo(f: (String.(Int) -> Unit)?) {
    f?.invoke(<caret>"", 1)
}
