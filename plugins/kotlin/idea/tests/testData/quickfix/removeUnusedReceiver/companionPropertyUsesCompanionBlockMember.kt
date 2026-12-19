// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions

class Registry {
    companion {
        fun defaultName() = "reg"
    }
}

companion val <caret>Registry.description: String get() = "name=" + defaultName()
