package test;

public class Message {
    public String quote(String label) {
        return "$" + label + "Suffix";
    }

    public String keepCustomPlus(String label) {
        return label + ':';
    }

    public String keepObjectConversion(Object value) {
        return "[" + value + "]";
    }

    public String keepFormFeed(String label) {
        return "[" + label + '\014';
    }
}
