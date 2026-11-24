// COMPILER_ARGUMENTS: -Xcontext-parameters

interface A
interface B
object C : A, B
object D : A, B

context(<caret>_: List<T>)
fun <T : A> action() {}

fun usage() {
    context(listOf(C, D)) {
        action<A>()
    }
}