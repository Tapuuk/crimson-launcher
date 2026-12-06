import java.io.FileWriter;

public class Hello {
    public static void main(String[] args) throws Exception {
        String line = "hello " + System.getProperty("java.version") + " " + System.getProperty("os.arch");
        System.out.println(line);
        try (FileWriter w = new FileWriter(args[0])) {
            w.write(line);
        }
    }
}
