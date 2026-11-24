// COMPILER_ARGUMENTS: -Xcontext-parameters -Xcallable-references-to-contextual

context(<caret>_: String?)
fun action() {}

fun usage() {
    context(null as String?) {
        val reference: () -> Unit = ::action
    }
}