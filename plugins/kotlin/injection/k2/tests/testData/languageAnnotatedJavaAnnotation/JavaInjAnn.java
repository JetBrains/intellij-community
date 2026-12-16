import org.intellij.lang.annotations.Language;

public @interface JavaInjAnn {
    @Language("kotlin") String kotlinValueAnn() default "";
    @Language("XML") String xmlValueAnn() default "";
    @Language("XML") String[] xmlValues() default {};
    String plainValue() default "";
}
