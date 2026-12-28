// COMPILER_ARGUMENTS: -XXLanguage:+CompanionBlocks -XXLanguage:+CompanionExtensions

class Meter {
    fun <caret>read(x: Int) = x
}

class Holder(val meter: Meter)

fun reader(holder: Holder): (Int) -> Int = holder.meter::read
