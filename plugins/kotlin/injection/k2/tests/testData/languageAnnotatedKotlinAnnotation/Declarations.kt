import org.intellij.lang.annotations.Language

annotation class InjAnn(
    @all:Language("kotlin") val kotlinValueAnn: String,
    @all:Language("XML") val xmlValueAnn: String,
    val plainValue: String = ""
)

annotation class GetterInjAnn(
    @get:Language("kotlin") val kotlinValueAnn: String,
    @get:Language("XML") val xmlValueAnn: String,
    val plainValue: String = ""
)

class Param {
    fun annParam(@Language("kotlin") kotlinValueAnn: String, @Language("XML") xmlValueAnn: String) {}
}
