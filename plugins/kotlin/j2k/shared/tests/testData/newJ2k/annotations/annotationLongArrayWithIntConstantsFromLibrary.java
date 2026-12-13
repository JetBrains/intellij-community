public class Test {
    private static final int LEFT = 1;
    private static final int RIGHT = 2;

    @Ann(intValues = {LEFT, RIGHT})
    private int alignment;

    @Values({LEFT, RIGHT})
    private int state;

    @Values(LEFT)
    private int single;
}
