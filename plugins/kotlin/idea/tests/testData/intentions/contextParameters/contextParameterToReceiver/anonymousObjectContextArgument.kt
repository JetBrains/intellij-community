// COMPILER_ARGUMENTS: -Xcontext-parameters

interface A
interface B

context(<caret>_: B)
fun action() {}

fun usage() {
    context(object : A, B {}) {
        action()
    }
}