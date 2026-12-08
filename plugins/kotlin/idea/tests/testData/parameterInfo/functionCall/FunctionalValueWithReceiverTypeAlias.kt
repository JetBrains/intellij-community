typealias Handler = String.(Int) -> Unit

fun foo(f: Handler) {
    "".f(<caret>1)
}
