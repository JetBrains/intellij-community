// COMPILER_ARGUMENTS: -Xcontext-parameters -Xcallable-references-to-contextual

context(<caret>_: List<String>)
fun action() {}

fun usage() {
    context(listOf("value")) {
        val reference: () -> Unit = ::action
    }
}