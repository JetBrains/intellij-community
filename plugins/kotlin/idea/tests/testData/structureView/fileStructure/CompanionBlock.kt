// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions

class Foo {
    companion object {
        val inCompanionObject: String = "hello"

        fun inCompanionObject() {}
    }

    companion {
        val inCompanionBlock: String = "hello"

        fun inCompanionBlock() {}
    }

    val foo: String = "foo"
}

class Empty {
    companion {
    }
}
