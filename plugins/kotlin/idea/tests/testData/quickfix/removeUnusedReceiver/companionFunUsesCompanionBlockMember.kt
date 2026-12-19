// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions

class Registry {
    companion {
        fun defaultName() = "reg"
    }
}

companion fun <caret>Registry.describe() = "name=" + defaultName()
