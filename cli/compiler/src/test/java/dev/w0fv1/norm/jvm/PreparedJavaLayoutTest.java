package dev.w0fv1.norm.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.w0fv1.norm.value.Sha256Digest;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

final class PreparedJavaLayoutTest {
  @TempDir Path root;

  @Test
  void readsAuthoritativeLayoutAndRejectsChangedInputs() throws Exception {
    Path classes = Files.createDirectory(root.resolve("classes"));
    Path resource = Files.writeString(classes.resolve("resource.txt"), "one");
    Path jar =
        Files.write(
            root.resolve("library.jar"),
            zip(
                java.util.Map.of(
                    "First.class", classFile("First"), "Second.class", classFile("Second"))));
    List<String> classpath = List.of("classes", "library.jar");
    PreparedJavaLayout.write(root, classpath, List.of());
    Path sidecar = root.resolve(PreparedJavaLayout.ENTRY);
    byte[] layout = Files.readAllBytes(sidecar);
    PreparedJavaLayout.write(root, classpath, List.of());
    assertArrayEquals(layout, Files.readAllBytes(sidecar));
    var reorderedEntries = new java.util.LinkedHashMap<String, byte[]>();
    reorderedEntries.put("application.json", new byte[] {1});
    reorderedEntries.put(PreparedJavaLayout.ENTRY, layout);
    Path executable = executable(root, zip(reorderedEntries));
    assertTrue(
        PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of()).isEmpty());
    executable = executableWithLayout(root);
    Files.writeString(sidecar, "different sidecar");

    var expected = JavaLinkageGraph.scan(List.of(classes, jar), List.of()).layout();
    assertEquals(
        expected,
        PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of()).orElseThrow());
    assertTrue(
        PreparedJavaLayout.read(executable, root, List.of(jar, classes), List.of()).isEmpty());
    assertTrue(
        PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of("other"))
            .isEmpty());

    byte[] validExecutable = Files.readAllBytes(executable);
    byte[] invalidFooter = validExecutable.clone();
    invalidFooter[invalidFooter.length - 15] ^= 1;
    Files.write(executable, invalidFooter);
    assertTrue(
        PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of()).isEmpty());
    Files.write(executable, validExecutable);

    String property = "jdk.util.jar.enableMultiRelease";
    String previous = System.getProperty(property);
    try {
      System.setProperty(property, "force".equals(previous) ? "false" : "force");
      assertTrue(
          PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of()).isEmpty());
    } finally {
      if (previous == null) System.clearProperty(property);
      else System.setProperty(property, previous);
    }

    Files.writeString(classes.resolve("another.txt"), "extra");
    assertTrue(
        PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of()).isEmpty());
    Files.delete(classes.resolve("another.txt"));
    var timestamp = Files.getLastModifiedTime(resource);
    Files.writeString(resource, "two");
    Files.setLastModifiedTime(resource, timestamp);
    assertEquals(timestamp, Files.getLastModifiedTime(resource));
    assertTrue(
        PreparedJavaLayout.read(executable, root, List.of(classes, jar), List.of()).isEmpty());
  }

  @Test
  void oldOrCorruptedExecutableCanUseTheOrdinaryScanAndPureNormHasNoLayout() throws Exception {
    Path classes = Files.createDirectory(root.resolve("classes"));
    PreparedJavaLayout.write(root, List.of("classes"), List.of());
    assertFalse(Files.exists(root.resolve(PreparedJavaLayout.ENTRY)));
    Files.writeString(classes.resolve("only-resource.txt"), "pure Norm");
    PreparedJavaLayout.write(root, List.of("classes"), List.of());
    assertFalse(Files.exists(root.resolve(PreparedJavaLayout.ENTRY)));
    Path executable = executable(root, zip("application.json", new byte[] {1}));
    assertTrue(PreparedJavaLayout.read(executable, root, List.of(classes), List.of()).isEmpty());
    executable = executable(root, zip(PreparedJavaLayout.ENTRY, new byte[] {1, 2, 3}));
    assertTrue(PreparedJavaLayout.read(executable, root, List.of(classes), List.of()).isEmpty());
    byte[] bytes = Files.readAllBytes(executable);
    bytes[bytes.length - 15] ^= 1;
    Files.write(executable, bytes);
    assertTrue(PreparedJavaLayout.read(executable, root, List.of(classes), List.of()).isEmpty());
  }

  @Test
  void skipsLayoutForOneClassInAResourceJar() throws Exception {
    Path classes = Files.createDirectory(root.resolve("classes"));
    Files.writeString(classes.resolve("marker.txt"), "marker");
    try (var archive = new ZipOutputStream(Files.newOutputStream(root.resolve("math.jar")))) {
      archive.putNextEntry(new ZipEntry("Math.class"));
      archive.write(classFile("Math"));
      archive.closeEntry();
      archive.putNextEntry(new ZipEntry("assets/payload.bin"));
      archive.write(new byte[1024]);
      archive.closeEntry();
    }

    PreparedJavaLayout.write(root, List.of("classes", "math.jar"), List.of());

    assertFalse(Files.exists(root.resolve(PreparedJavaLayout.ENTRY)));
  }

  @Test
  void skipsLayoutWhenResourcesDominateMultipleClasses() throws Exception {
    try (var archive = new ZipOutputStream(Files.newOutputStream(root.resolve("library.jar")))) {
      archive.setLevel(0);
      for (String name : List.of("First", "Second", "Third")) {
        archive.putNextEntry(new ZipEntry(name + ".class"));
        archive.write(classFile(name));
        archive.closeEntry();
      }
      archive.putNextEntry(new ZipEntry("assets/payload.bin"));
      archive.write(new byte[4 * 1024 * 1024]);
      archive.closeEntry();
    }

    PreparedJavaLayout.write(root, List.of("library.jar"), List.of());

    assertFalse(Files.exists(root.resolve(PreparedJavaLayout.ENTRY)));
  }

  @Test
  void leavesUnsupportedClassVersionsForTheRuntimeScan() throws Exception {
    byte[] future = classFile("Future");
    future[6] = 0x7f;
    Files.write(
        root.resolve("library.jar"),
        zip(java.util.Map.of("Ordinary.class", classFile("Ordinary"), "Future.class", future)));

    PreparedJavaLayout.write(root, List.of("library.jar"), List.of());

    assertFalse(Files.exists(root.resolve(PreparedJavaLayout.ENTRY)));
  }

  private static byte[] classFile(String name) {
    var type = new ClassWriter(0);
    type.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
    type.visitEnd();
    return type.toByteArray();
  }

  static Path executableWithLayout(Path root) throws Exception {
    return executable(
        root,
        zip(PreparedJavaLayout.ENTRY, Files.readAllBytes(root.resolve(PreparedJavaLayout.ENTRY))));
  }

  private static Path executable(Path root, byte[] zip) throws Exception {
    Path executable = root.resolve("application.exe");
    try (var out = new DataOutputStream(Files.newOutputStream(executable))) {
      out.write(new byte[] {'M', 'Z'});
      out.write(zip);
      out.writeLong(zip.length);
      out.write(Sha256Digest.compute(zip).bytes());
      out.writeBytes("NORMAPP1");
    }
    return executable;
  }

  private static byte[] zip(String name, byte[] contents) throws Exception {
    return zip(java.util.Map.of(name, contents));
  }

  private static byte[] zip(java.util.Map<String, byte[]> entries) throws Exception {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (var entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
      }
    }
    return bytes.toByteArray();
  }
}
