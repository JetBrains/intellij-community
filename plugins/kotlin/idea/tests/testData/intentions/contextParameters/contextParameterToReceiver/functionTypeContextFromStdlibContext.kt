// COMPILER_ARGUMENTS: -Xcontext-parameters -Xcallable-references-to-contextual

context(<caret>_: Function0<Unit>)
fun action() {}

fun usage() {
    context({}) {
        val reference: () -> Unit = ::action
    }
}