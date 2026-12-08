suspend fun foo(f: suspend String.(Int) -> Unit) {
    "".f(<caret>1)
}
