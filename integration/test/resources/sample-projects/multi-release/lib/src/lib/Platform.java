package lib;

public class Platform {
    public static String name() {
        return "base";
    }

    public static String describe() {
        return name() + "/" + Helper.name();
    }
}
