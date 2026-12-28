// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions
// SHOULD_FAIL_WITH: Callable reference won't be processed: newMeter()::read

class Meter {
    fun <caret>read(x: Int) = x
}

fun newMeter(): Meter = Meter()

fun reader(): (Int) -> Int = newMeter()::read
