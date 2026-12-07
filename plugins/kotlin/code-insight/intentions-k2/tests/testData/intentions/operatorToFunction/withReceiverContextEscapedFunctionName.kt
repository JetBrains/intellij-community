// WITH_STDLIB
fun String.`my p`(
    block: String.() -> Unit,
) {
    with(42) {
        block<caret>()
    }
}