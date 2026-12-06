import java.io.File;

/** Runs until the file named by its first argument exists. */
public class Hold {
    public static void main(String[] args) throws Exception {
        File release = new File(args[0]);
        while (!release.exists()) Thread.sleep(100);
    }
}
