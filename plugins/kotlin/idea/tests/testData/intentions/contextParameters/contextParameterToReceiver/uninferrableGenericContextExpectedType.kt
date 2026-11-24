// COMPILER_ARGUMENTS: -Xcontext-parameters
// K2_AFTER_ERROR: CANNOT_INFER_PARAMETER_TYPE
// K2_AFTER_ERROR: CANNOT_INFER_PARAMETER_TYPE

interface A
interface B
object C : A, B
object D : A, B

context(<caret>_: List<T>)
fun <T : A> action() {}

fun usage() {
    context(listOf(C, D)) {
        action()
    }
}