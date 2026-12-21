import org.intellij.lang.annotations.Language

annotation class InjAnn(
    @Language("kotlin") val kotlinValueAnn: String,
    @Language("XML") val xmlValueAnn: String,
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
