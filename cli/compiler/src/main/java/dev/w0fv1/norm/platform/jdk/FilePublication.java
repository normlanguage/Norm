package dev.w0fv1.norm.platform.jdk;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class FilePublication {
  public static void publish(Path source, Path destination) throws IOException {
    publish(
        destination,
        pending ->
            Files.copy(
                source,
                pending,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.COPY_ATTRIBUTES));
  }

  public static void publish(Path destination, Writer writer) throws IOException {
    Path target = destination.toAbsolutePath().normalize();
    Files.createDirectories(target.getParent());
    Path pending = Files.createTempFile(target.getParent(), ".norm-publish-", ".part");
    try {
      writer.write(pending);
      try {
        Files.move(
            pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException exception) {
        Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException | RuntimeException | Error failure) {
      try {
        Files.deleteIfExists(pending);
      } catch (IOException cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
    Files.deleteIfExists(pending);
  }

  @FunctionalInterface
  public interface Writer {
    void write(Path pending) throws IOException;
  }

  private FilePublication() {}
}
