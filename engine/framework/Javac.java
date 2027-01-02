import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * javac, but the classes go into a ZIP file: Android has classes whose names differ in upper and lower case only, which macOS
 * would write over each other.
 *
 *     java Javac.java OUT.zip SOURCES.txt OPTION...
 */
public class Javac {
    public static void main(String[] args) throws IOException {
        List<File> sources = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(args[1]))) {
            sources.add(new File(line.replace("\"", "")));
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        Map<String, ByteArrayOutputStream> classes = new TreeMap<>();
        StandardJavaFileManager files = javac.getStandardFileManager(null, null, null);
        JavaFileManager into = new ForwardingJavaFileManager<>(files) {
            @Override
            public JavaFileObject getJavaFileForOutput(Location to, String name, JavaFileObject.Kind kind, FileObject from) throws IOException {
                if (kind == JavaFileObject.Kind.SOURCE) {
                    return super.getJavaFileForOutput(to, name, kind, from);    // what annotation processors write, into -s
                }
                String path = name.replace('.', '/') + kind.extension;
                return new SimpleJavaFileObject(URI.create("mem:///" + path), kind) {
                    @Override
                    public OutputStream openOutputStream() {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        synchronized (classes) {
                            classes.put(path, bytes);
                        }
                        return bytes;
                    }
                };
            }
        };
        List<String> options = List.of(args).subList(2, args.length);
        if (!javac.getTask(new PrintWriter(System.err, true), into, null, options, null, files.getJavaFileObjectsFromFiles(sources)).call()) {
            System.exit(1);
        }
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[0]))))) {
            zip.setLevel(1);
            for (Map.Entry<String, ByteArrayOutputStream> c : classes.entrySet()) {
                zip.putNextEntry(new ZipEntry(c.getKey()));
                c.getValue().writeTo(zip);
            }
        }
    }
}
