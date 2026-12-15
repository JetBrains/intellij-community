// WITH_STDLIB
// WITH_DEFAULT_VALUE: false
// COMPILER_ARGUMENTS: -Xcontext-parameters
// LANGUAGE_VERSION: 2.2

context(s: String, n: Int)
fun foo(): Int {
    return <selection>s.length</selection> + n
}
