import java.io.FileWriter;

/** Writes its second argument to the file named by its first. */
public class Echo {
    public static void main(String[] args) throws Exception {
        try (FileWriter w = new FileWriter(args[0])) {
            w.write(args[1]);
        }
    }
}
