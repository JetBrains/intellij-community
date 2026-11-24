// COMPILER_ARGUMENTS: -Xcontext-parameters

interface A
interface B
object C : A, B
object D : A, B

context(<caret>_: List<A>)
fun action() {}

fun usage() {
    context(listOf(C, D)) {
        action()
    }
}