package dev.w0fv1.norm.build;

import com.google.gson.JsonObject;
import dev.w0fv1.norm.application.CompiledApplication;
import dev.w0fv1.norm.application.PreparedApplicationWriter;
import dev.w0fv1.norm.application.TemporaryDirectory;
import dev.w0fv1.norm.jvm.PreparedJavaLayout;
import dev.w0fv1.norm.platform.jdk.FilePublication;
import dev.w0fv1.norm.runtime.PreparedApplication;
import dev.w0fv1.norm.value.ApplicationBundleFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ApplicationBundleWriter {
  Path write(CompiledApplication application, Path destination) throws IOException {
    Path output = destination.toAbsolutePath().normalize();
    try (var workspace = new TemporaryDirectory()) {
      Path root = workspace.path().resolve("bundle");
      var prepared = writeDirectory(application, root);
      Path temporary = workspace.path().resolve("application.zip");
      writeArchive(root, temporary, prepared);
      FilePublication.publish(temporary, output);
    }
    return output;
  }

  void writeArchive(Path root, Path output, PreparedApplication prepared) throws IOException {
    PreparedJavaLayout.write(root, prepared.classpath(), prepared.moduleRoots());
    try (var archive = new ZipOutputStream(Files.newOutputStream(output));
        var files = Files.walk(root)) {
      Path layout = root.resolve(PreparedJavaLayout.ENTRY);
      if (Files.isRegularFile(layout)) archiveFile(archive, root, layout);
      for (Path file :
          files.filter(Files::isRegularFile).filter(path -> !path.equals(layout)).sorted().toList())
        archiveFile(archive, root, file);
    }
  }

  private static void archiveFile(ZipOutputStream archive, Path root, Path file)
      throws IOException {
    var entry = new ZipEntry(root.relativize(file).toString().replace('\\', '/'));
    entry.setTime(0);
    archive.putNextEntry(entry);
    Files.copy(file, archive);
    archive.closeEntry();
  }

  PreparedApplication writeDirectory(CompiledApplication application, Path directory)
      throws IOException {
    var content = new PreparedApplicationWriter().capture(application);
    Path entry = content.materialize(directory);
    var descriptor = new JsonObject();
    descriptor.addProperty("formatVersion", ApplicationBundleFormat.FORMAT_VERSION);
    descriptor.addProperty("entry", directory.relativize(entry).toString().replace('\\', '/'));
    Files.writeString(directory.resolve(ApplicationBundleFormat.DESCRIPTOR), descriptor.toString());
    return content.application();
  }
}
