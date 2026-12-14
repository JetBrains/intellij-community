// COMPILER_ARGUMENTS: -Xcompanion-blocks
class D {
    companion {
        val Foo: String = ""

        var FOO_BAR: Int = 0

        var _FOO: Int = 0

        lateinit var `with bad symbols`: String
    }
}
