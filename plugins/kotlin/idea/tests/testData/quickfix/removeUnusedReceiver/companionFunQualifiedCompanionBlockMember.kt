// "Remove redundant receiver parameter" "true"
// COMPILER_ARGUMENTS: -Xcompanion-blocks-and-extensions

class Registry {
    companion {
        fun defaultName() = "reg"
    }
}

companion fun <caret>Registry.explicit() = Registry.defaultName()

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.quickFix.RemoveReceiverParameterFix
