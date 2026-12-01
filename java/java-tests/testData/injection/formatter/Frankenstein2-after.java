public class Test {
    public static void main() {
        //language=XML
        String xml = "<caret><a   x='1'>b</a>";
        //language=XML
        String addXml = "  <b   y='2'/>" + 1;
        String foo = xml + addXml;
    }
}