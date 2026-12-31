package app;

public class Main {
  static org.slf4j.Logger logger;

  static String greeting() {
    return "Hello " + lib.Lib.name();
  }

  public static void main(String[] args) {
    System.out.println(greeting());
  }
}
