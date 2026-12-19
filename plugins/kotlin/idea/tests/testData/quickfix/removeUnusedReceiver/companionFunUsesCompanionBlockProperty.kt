// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions

class Registry {
    companion {
        val defaultName = "reg"
    }
}

companion fun <caret>Registry.describe() = "name=" + defaultName
