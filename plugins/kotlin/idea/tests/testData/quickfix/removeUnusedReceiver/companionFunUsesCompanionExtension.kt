// "Remove redundant receiver parameter" "false"
// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions

class Registry {
    companion {
        fun defaultName() = "reg"
    }
}

companion fun Registry.describe() = "name=" + Registry.defaultName()

companion fun <caret>Registry.twice() = describe() + describe()
