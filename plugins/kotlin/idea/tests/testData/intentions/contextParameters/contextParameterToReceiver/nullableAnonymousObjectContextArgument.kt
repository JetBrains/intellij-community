// COMPILER_ARGUMENTS: -Xcontext-parameters

interface B

context(<caret>_: B?)
fun action() {}

fun usage(flag: Boolean) {
    context(if (flag) object : B {} else null) {
        action()
    }
}