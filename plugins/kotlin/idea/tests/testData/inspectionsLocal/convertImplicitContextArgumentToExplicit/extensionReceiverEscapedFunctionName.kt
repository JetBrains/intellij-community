// COMPILER_ARGUMENTS: -Xcontext-parameters
// COMPILER_ARGUMENTS: -Xexplicit-context-arguments

class Logger

context(log: Logger)
fun process(data: String) {}

fun Logger.`my test`() {
    <caret>process(data = "hello")
}
