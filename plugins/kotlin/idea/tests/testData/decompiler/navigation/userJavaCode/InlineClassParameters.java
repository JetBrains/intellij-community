import testData.libraries.*;

class TestInlineClassParameters {
    void foo() {
        InlineClassParametersKt.withWrapper("a", 1);
        InlineClassParametersKt.withWrapper("b", true);
        InlineClassParametersKt.wrapperExtension("c", "d");
        new WrapperHolder().hold("e");
    }
}