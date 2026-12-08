fun foo(f: String.(Int) -> Unit) {
    with("") {
        f(<caret>1)
    }
}
