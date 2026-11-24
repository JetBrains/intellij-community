// COMPILER_ARGUMENTS: -Xcontext-parameters

open class Base
class Sub : Base()

context(<caret>_: Base)
fun action() {}

fun Sub.action() {}

fun usage() {
    context(Sub()) {
        action()
    }
}