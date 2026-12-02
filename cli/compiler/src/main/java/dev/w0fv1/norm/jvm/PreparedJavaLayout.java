package dev.w0fv1.norm.jvm;

import dev.w0fv1.norm.value.ApplicationBundleFormat;
import dev.w0fv1.norm.value.Sha256Digest;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.module.FindException;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReference;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;

public final class PreparedJavaLayout {
  public static final String ENTRY = "java-linkage-layout.bin";
  private static final String FORMAT = "norm-java-linkage-layout-1";
  private static final int HASH_BYTES = 32;
  private static final int MAX_BYTES = 64 * 1024 * 1024;
  private static final long ASSET_BYTES_PER_CLASS = 1024 * 1024;

  private PreparedJavaLayout() {}

  public static void write(Path root, List<String> classpath, List<String> moduleRoots)
      throws IOException {
    root = root.toAbsolutePath().normalize();
    List<Path> paths = classpath.stream().map(root::resolve).toList();
    List<String> relative = names(root, paths);
    if (!hasJavaInputs(paths)) return;
    JavaLinkageGraph graph;
    try {
      graph = JavaLinkageGraph.scan(paths, moduleRoots);
    } catch (FindException | IOException | IllegalArgumentException exception) {
      return;
    }
    if (graph.owners().size() < 2) return;
    var assets = files(paths);
    long remainingBudget = ASSET_BYTES_PER_CLASS * graph.owners().size();
    for (Path asset : assets) {
      remainingBudget -= Files.size(asset);
      if (remainingBudget < 0) return;
    }
    var inputs = fingerprints(root, assets);
    var layout = graph.layout();
    Path packed = root.resolve(ENTRY);
    try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(packed)))) {
      out.writeUTF(FORMAT);
      strings(out, view());
      strings(out, relative);
      strings(out, moduleRoots);
      out.writeInt(inputs.size());
      for (var entry : inputs.entrySet()) {
        out.writeUTF(entry.getKey());
        out.write(entry.getValue().bytes());
      }
      out.writeInt(layout.nodes().size());
      for (var node : layout.nodes()) {
        out.writeUTF(root.relativize(node.path()).toString().replace('\\', '/'));
        out.write(Sha256Digest.parse(node.content()).bytes());
        strings(out, node.classes().stream().sorted().toList());
        strings(out, node.modules().stream().map(module -> module.descriptor().name()).toList());
      }
      for (var edge : layout.edges()) ints(out, edge.stream().sorted().toList());
    }
    if (Files.size(packed) > MAX_BYTES) Files.delete(packed);
  }

  static Optional<JavaLinkageLayout> read(
      Path executable, Path root, List<Path> paths, List<String> moduleRoots) {
    try {
      byte[] bytes = verifiedLayout(executable);
      if (bytes == null) return Optional.empty();
      try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
        if (!FORMAT.equals(in.readUTF())
            || !view().equals(strings(in))
            || !names(root, paths).equals(strings(in))
            || !moduleRoots.equals(strings(in))) return Optional.empty();
        var manifest = new TreeMap<String, Sha256Digest>();
        int fileCount = count(in, HASH_BYTES + 2);
        for (int index = 0; index < fileCount; index++) manifest.put(in.readUTF(), digest(in));
        if (!manifest.equals(fingerprints(root, files(paths)))) return Optional.empty();
        int nodeCount = count(in, HASH_BYTES + 10);
        var nodes = new ArrayList<JavaLinkageLayout.Node>(nodeCount);
        var owners = new TreeMap<String, Integer>();
        var modulesByPath = new java.util.HashMap<Path, ModuleFinder>();
        for (int index = 0; index < nodeCount; index++) {
          Path path = root.resolve(in.readUTF()).normalize();
          if (!paths.contains(path)) return Optional.empty();
          String content = digest(in).value();
          var classes = Set.copyOf(strings(in));
          for (var name : classes) if (owners.put(name, index) != null) return Optional.empty();
          var modules = new ArrayList<ModuleReference>();
          for (var name : strings(in)) {
            var finder = modulesByPath.computeIfAbsent(path, ModuleFinder::of);
            modules.add(
                finder.find(name).orElseThrow(() -> new IOException("missing Java module")));
          }
          nodes.add(new JavaLinkageLayout.Node(path, classes, content, List.copyOf(modules)));
        }
        var edges = new ArrayList<Set<Integer>>(nodeCount);
        for (int index = 0; index < nodeCount; index++) edges.add(Set.copyOf(ints(in, nodeCount)));
        if (in.read() != -1) return Optional.empty();
        return Optional.of(
            new JavaLinkageLayout(
                List.copyOf(nodes),
                Map.copyOf(owners),
                JavaLinkageLayout.components(edges),
                List.copyOf(edges)));
      }
    } catch (IOException | FindException | IllegalArgumentException exception) {
      return Optional.empty();
    }
  }

  private static byte[] verifiedLayout(Path executable) throws IOException {
    byte[] magic = ApplicationBundleFormat.EXECUTABLE_MAGIC.getBytes(StandardCharsets.US_ASCII);
    try (var file = FileChannel.open(executable)) {
      long footerOffset = file.size() - Long.BYTES - HASH_BYTES - magic.length;
      if (footerOffset < 0) return null;
      file.position(footerOffset);
      var source = Channels.newInputStream(file);
      var footer = new DataInputStream(source);
      long length = footer.readLong();
      byte[] expected = footer.readNBytes(HASH_BYTES);
      if (length <= 0
          || length > footerOffset
          || !Arrays.equals(magic, footer.readNBytes(magic.length))) return null;
      file.position(footerOffset - length);
      var digest = Sha256Digest.algorithm();
      var bounded =
          new InputStream() {
            private long remaining = length;

            @Override
            public int read() throws IOException {
              if (remaining == 0) return -1;
              int value = source.read();
              if (value >= 0) remaining--;
              return value;
            }

            @Override
            public int read(byte[] bytes, int offset, int count) throws IOException {
              if (count == 0) return 0;
              if (remaining == 0) return -1;
              int read = source.read(bytes, offset, (int) Math.min(count, remaining));
              if (read > 0) remaining -= read;
              return read;
            }
          };
      try (var checked = new DigestInputStream(bounded, digest);
          var zip = new ZipInputStream(checked)) {
        var entry = zip.getNextEntry();
        if (entry == null || !ENTRY.equals(entry.getName()) || entry.getSize() > MAX_BYTES)
          return null;
        byte[] bytes = zip.readNBytes(MAX_BYTES + 1);
        if (bytes.length == 0 || bytes.length > MAX_BYTES) return null;
        checked.transferTo(OutputStream.nullOutputStream());
        return Arrays.equals(expected, digest.digest()) ? bytes : null;
      }
    }
  }

  private static List<String> view() {
    return List.of(
        Runtime.version().toString(),
        JarFile.runtimeVersion().toString(),
        System.getProperty("jdk.util.jar.enableMultiRelease", "true"),
        System.getProperty("java.vendor"));
  }

  private static List<String> names(Path root, List<Path> paths) {
    return paths.stream().map(path -> root.relativize(path).toString().replace('\\', '/')).toList();
  }

  private static boolean hasJavaInputs(List<Path> paths) throws IOException {
    for (Path path : paths) if (Files.isRegularFile(path)) return true;
    for (Path path : paths) {
      if (!Files.isDirectory(path)) continue;
      try (var files = Files.walk(path)) {
        if (files.anyMatch(
            file -> file.getFileName().toString().endsWith(".class") && Files.isRegularFile(file)))
          return true;
      }
    }
    return false;
  }

  private static List<Path> files(List<Path> paths) throws IOException {
    var inputs = new ArrayList<Path>();
    for (Path path : paths) {
      if (Files.isDirectory(path)) {
        try (var files = Files.walk(path)) {
          inputs.addAll(files.filter(Files::isRegularFile).toList());
        }
      } else {
        inputs.add(path);
      }
    }
    return inputs;
  }

  private static Map<String, Sha256Digest> fingerprints(Path root, List<Path> files)
      throws IOException {
    var hashes = new TreeMap<String, Sha256Digest>();
    for (Path file : files)
      hashes.put(root.relativize(file).toString().replace('\\', '/'), Sha256Digest.compute(file));
    return hashes;
  }

  private static void strings(DataOutputStream out, Collection<String> values) throws IOException {
    out.writeInt(values.size());
    for (String value : values) out.writeUTF(value);
  }

  private static List<String> strings(DataInputStream in) throws IOException {
    int size = count(in, 2);
    var values = new ArrayList<String>(size);
    for (int index = 0; index < size; index++) values.add(in.readUTF());
    return List.copyOf(values);
  }

  private static void ints(DataOutputStream out, Collection<Integer> values) throws IOException {
    out.writeInt(values.size());
    for (int value : values) out.writeInt(value);
  }

  private static List<Integer> ints(DataInputStream in, int limit) throws IOException {
    int size = count(in, 4);
    var values = new ArrayList<Integer>(size);
    for (int index = 0; index < size; index++) {
      int value = in.readInt();
      if (value < 0 || value >= limit) throw new IOException("invalid Java linkage node");
      values.add(value);
    }
    return List.copyOf(values);
  }

  private static int count(DataInputStream in, int minimumBytes) throws IOException {
    int count = in.readInt();
    if (count < 0 || count > in.available() / minimumBytes)
      throw new IOException("invalid Java linkage layout size");
    return count;
  }

  private static Sha256Digest digest(DataInputStream in) throws IOException {
    byte[] bytes = new byte[HASH_BYTES];
    in.readFully(bytes);
    return Sha256Digest.fromBytes(bytes);
  }
}
