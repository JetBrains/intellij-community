// COMPILER_ARGUMENTS: -Xcompanion-blocks
class Bar {
    companion {
        val Singleton = Bar()
        var FOO_BAR: Int = 0
    }
}
