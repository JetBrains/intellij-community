package testing;

public class Bean implements HasCount {
    private int count;
    @Override public int hit() { return count; }
    public void setCount(int count) { this.count = count; }
}