package dev.w0fv1.norm.platform.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FilePublicationTest {
  @TempDir Path directory;

  @Test
  void publishesCompletedFileFromDestinationDirectory() throws IOException {
    Path target = directory.resolve("program.exe");
    Files.writeString(target, "previous");

    FilePublication.publish(
        target,
        pending -> {
          assertEquals(directory, pending.getParent());
          Files.writeString(pending, "completed");
          assertEquals("previous", Files.readString(target));
        });

    assertEquals("completed", Files.readString(target));
    try (var files = Files.list(directory)) {
      assertEquals(List.of(target), files.toList());
    }
  }

  @Test
  void failedWriterKeepsPreviousFileAndRemovesPartialOutput() throws IOException {
    Path target = directory.resolve("program.exe");
    Files.writeString(target, "previous");

    assertThrows(
        IOException.class,
        () ->
            FilePublication.publish(
                target,
                pending -> {
                  Files.writeString(pending, "partial");
                  throw new IOException("write failed");
                }));

    assertEquals("previous", Files.readString(target));
    try (var files = Files.list(directory)) {
      assertEquals(List.of(target), files.toList());
    }
  }
}
