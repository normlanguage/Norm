package dev.w0fv1.norm.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.w0fv1.norm.stdlib.StandardLibrary;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.FileChangeType;
import org.eclipse.lsp4j.FileEvent;
import org.eclipse.lsp4j.FormattingOptions;
import org.eclipse.lsp4j.MessageActionItem;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.ReferenceContext;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.RenameParams;
import org.eclipse.lsp4j.ShowMessageRequestParams;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.services.LanguageClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LanguageServerTest {
  @TempDir Path temporaryDirectory;
  private static dev.w0fv1.norm.project.ProjectEnvironment environment;
  private final java.util.List<LanguageServer> servers = new java.util.ArrayList<>();

  @org.junit.jupiter.api.BeforeAll
  static void prepareEnvironment() throws Exception {
    environment =
        dev.w0fv1.norm.project.ProjectEnvironment.bootstrap(
            new dev.w0fv1.norm.runtime.NormRuntime());
  }

  private LanguageServer server() {
    var server = new LanguageServer(new dev.w0fv1.norm.workspace.Workspace(environment));
    servers.add(server);
    return server;
  }

  @org.junit.jupiter.api.AfterEach
  void closeServers() {
    servers.forEach(LanguageServer::close);
  }

  @Test
  void registersProjectInputWatchesAndRemovesThemWhenTheLastDocumentCloses() throws Exception {
    Path provider = Files.createDirectories(temporaryDirectory.resolve("dependencies/provider"));
    Path jar = provider.resolve("external.jar");
    try (var archive = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
      archive.finish();
    }
    Files.writeString(
        provider.resolve("module.norm"),
        "Module module() { return module(name: \"provider\", version: 1, binding: jarBinding("
            + "target: localJar(path: \"external.jar\", integrity: sha256(\""
            + dev.w0fv1.norm.value.Sha256Digest.compute(jar).value()
            + "\")), api: [])) }");
    Path root = Files.createDirectories(temporaryDirectory.resolve("sample"));
    Files.writeString(
        root.resolve("module.norm"),
        "Module module() { return module(name: \"sample\", version: 1, dependencies: ["
            + "dependency(repository: \"github\", name: \"provider\", version: 1)]) }");
    Path entry = Files.writeString(root.resolve("Main.norm"), "package sample Void main() {}");
    var server = server();
    var client = new RecordingClient();
    server.connect(client);
    client.rejectRegistration = true;
    var watchedFiles = new org.eclipse.lsp4j.DidChangeWatchedFilesCapabilities(true);
    watchedFiles.setRelativePatternSupport(true);
    var workspaceCapabilities = new org.eclipse.lsp4j.WorkspaceClientCapabilities();
    workspaceCapabilities.setDidChangeWatchedFiles(watchedFiles);
    var capabilities = new org.eclipse.lsp4j.ClientCapabilities();
    capabilities.setWorkspace(workspaceCapabilities);
    var initialization = new org.eclipse.lsp4j.InitializeParams();
    initialization.setCapabilities(capabilities);
    server.initialize(initialization).get();
    server.initialized(new org.eclipse.lsp4j.InitializedParams());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(
                    entry.toUri().toString(), "norm", 1, Files.readString(entry))));
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(
        client.messages.stream()
            .anyMatch(message ->
                message.getType() == org.eclipse.lsp4j.MessageType.Error
                    && message.getMessage().contains("Unable to watch project inputs")));
    server
        .getTextDocumentService()
        .didChange(
            new DidChangeTextDocumentParams(
                new VersionedTextDocumentIdentifier(entry.toUri().toString(), 2),
                List.of(new TextDocumentContentChangeEvent(Files.readString(entry)))));
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertEquals(2, client.registrations.size());
    var registration = client.registrations.getLast().getRegistrations().getFirst();
    assertEquals("workspace/didChangeWatchedFiles", registration.getMethod());
    var options =
        (org.eclipse.lsp4j.DidChangeWatchedFilesRegistrationOptions)
            registration.getRegisterOptions();
    assertTrue(
        options.getWatchers().stream()
            .map(watch -> watch.getGlobPattern().getRight())
            .anyMatch(pattern ->
                pattern.getBaseUri().getRight().equals(provider.toUri().toString())
                    && pattern.getPattern().equals("external.jar")));
    server
        .getTextDocumentService()
        .didClose(
            new DidCloseTextDocumentParams(new TextDocumentIdentifier(entry.toUri().toString())));
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(
        client.unregistrations.stream()
            .flatMap(params -> params.getUnregisterations().stream())
            .anyMatch(unregistered -> unregistered.getId().equals(registration.getId())));
  }

  @Test
  void removesPendingInputRegistrationWhenTheServerCloses() throws Exception {
    Path entry = Files.writeString(temporaryDirectory.resolve("Main.norm"), "Void main() {}");
    var server = server();
    var client = new RecordingClient();
    var pending = new CompletableFuture<Void>();
    client.pendingRegistration = pending;
    server.connect(client);
    var watchedFiles = new org.eclipse.lsp4j.DidChangeWatchedFilesCapabilities(true);
    var workspaceCapabilities = new org.eclipse.lsp4j.WorkspaceClientCapabilities();
    workspaceCapabilities.setDidChangeWatchedFiles(watchedFiles);
    var capabilities = new org.eclipse.lsp4j.ClientCapabilities();
    capabilities.setWorkspace(workspaceCapabilities);
    var initialization = new org.eclipse.lsp4j.InitializeParams();
    initialization.setCapabilities(capabilities);
    server.initialize(initialization).get();
    server.initialized(new org.eclipse.lsp4j.InitializedParams());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(
                    entry.toUri().toString(), "norm", 1, Files.readString(entry))));
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertEquals(1, client.registrations.size());
    server.close();
    assertTrue(client.unregistrations.isEmpty());
    pending.complete(null);
    assertEquals(1, client.unregistrations.size());
    assertEquals(
        client.registrations.getFirst().getRegistrations().getFirst().getId(),
        client.unregistrations.getFirst().getUnregisterations().getFirst().getId());
    server.initialized(new org.eclipse.lsp4j.InitializedParams());
    assertEquals(1, client.registrations.size());
  }

  @Test
  void concurrentClosesWaitForInputPublicationWithoutHoldingWatchLock() throws Exception {
    var workspace = new dev.w0fv1.norm.workspace.Workspace(environment);
    var server = new LanguageServer(workspace);
    var testThread = Thread.currentThread();
    var publishing = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    workspace.onInputs(inputs -> {
      if (Thread.currentThread() == testThread) return;
      publishing.complete(null);
      release.join();
      server.initialized(new org.eclipse.lsp4j.InitializedParams());
    });
    workspace.update("untitled:close-test.norm", 1, "Void main() {}");

    var first = new CompletableFuture<Void>();
    var second = new CompletableFuture<Void>();
    var firstCloser =
        Thread.ofVirtual()
            .unstarted(() -> {
              server.close();
              first.complete(null);
            });
    try {
      publishing.get(15, java.util.concurrent.TimeUnit.SECONDS);
      firstCloser.start();
      boolean draining = false;
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < deadline) {
        if (java.util.Arrays.stream(firstCloser.getStackTrace())
            .anyMatch(frame ->
                frame.getClassName().equals("java.util.concurrent.ExecutorService")
                    && frame.getMethodName().equals("close"))) {
          draining = true;
          break;
        }
        Thread.sleep(5);
      }
      assertTrue(draining, "First close must await the publication executor");
      var secondStarted = new CompletableFuture<Void>();
      Thread.startVirtualThread(() -> {
        secondStarted.complete(null);
        server.close();
        second.complete(null);
      });
      secondStarted.get(5, java.util.concurrent.TimeUnit.SECONDS);
      org.junit.jupiter.api.Assertions.assertThrows(
          java.util.concurrent.TimeoutException.class,
          () -> second.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
    } finally {
      release.complete(null);
    }
    CompletableFuture.allOf(first, second).get(5, java.util.concurrent.TimeUnit.SECONDS);
  }

  @Test
  void offersRunCommandsForAnnotatedTestDeclarations() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    Path path = temporaryDirectory.resolve("test.norm");
    String text =
        "package sample import std.testing.Test @Test Void firstTest() {} Void helper() {}";
    Files.writeString(path, text);
    String uri = path.toUri().toString();
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
    var params = new org.eclipse.lsp4j.CodeLensParams(new TextDocumentIdentifier(uri));
    var lenses = server.getTextDocumentService().codeLens(params).get();
    assertEquals(1, lenses.size());
    assertEquals("norm.runTest", lenses.getFirst().getCommand().getCommand());
    assertEquals(List.of(uri, "sample.firstTest"), lenses.getFirst().getCommand().getArguments());
    server.shutdown().get();
  }

  @Test
  void formatsTheOpenBufferIncludingItsEmbeddedModule() throws Exception {
    try (LanguageServer server = server()) {
      server.connect(new RecordingClient());
      Path path = temporaryDirectory.resolve("main.norm");
      Files.writeString(path, "Void main() {}");
      String uri = path.toUri().toString();
      String text =
          "package sample\nModule module(){return module(name: \"sample\",version: 1)}\nVoid main(){}";
      var documents = server.getTextDocumentService();
      documents.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
      var params =
          new DocumentFormattingParams(
              new TextDocumentIdentifier(uri), new FormattingOptions(2, true));
      var edits = documents.formatting(params).get();
      assertEquals(1, edits.size());
      String formatted = edits.getFirst().getNewText();
      assertTrue(formatted.contains("Module module()"), formatted);
      assertTrue(formatted.contains("return module(name: \"sample\", version: 1)"), formatted);
      assertTrue(formatted.contains("Void main()"), formatted);
    }
  }

  @Test
  void advertisesAndServesWholeDocumentFormatting() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    String uri = "untitled:formatting";
    String text = "public main(){printLine(1)}";
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
    DocumentFormattingParams params = new DocumentFormattingParams();
    params.setTextDocument(new TextDocumentIdentifier(uri));
    params.setOptions(new FormattingOptions(2, true));

    var edits = server.getTextDocumentService().formatting(params).get();

    assertNotNull(
        server
            .initialize(new org.eclipse.lsp4j.InitializeParams())
            .get()
            .getCapabilities()
            .getDocumentFormattingProvider());
    assertEquals(1, edits.size());
    assertEquals("main() {\n  printLine(1)\n}\n", edits.getFirst().getNewText());
    assertEquals(new Position(0, 0), edits.getFirst().getRange().getStart());
    assertEquals(new Position(0, text.length()), edits.getFirst().getRange().getEnd());
  }

  @Test
  void publishesCompilerDiagnosticsForOpenDocuments() {
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(
                    "file:///invalid.norm", "norm", 1, "Void main() { missing(1) }")));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertNotNull(client.diagnostics);
    assertEquals(
        "NORM-NAME-0003", client.diagnostics.getDiagnostics().getFirst().getCode().getLeft());
  }

  @Test
  void keepsStandaloneOpenDocumentsInSeparateCompilationSessions() throws Exception {
    Path first = temporaryDirectory.resolve("First.norm");
    Path second = temporaryDirectory.resolve("Second.norm");
    String source = "Void main() {}";
    Files.writeString(first, source);
    Files.writeString(second, source);
    String firstUri = first.toUri().toString();
    String secondUri = second.toUri().toString();
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);

    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(firstUri, "norm", 1, source)));
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(secondUri, "norm", 1, source)));
    server
        .getWorkspaceService()
        .didChangeWatchedFiles(
            new DidChangeWatchedFilesParams(
                List.of(
                    new FileEvent(firstUri, FileChangeType.Changed),
                    new FileEvent(secondUri, FileChangeType.Changed))));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(client.diagnosticsByUri.get(firstUri).getDiagnostics().isEmpty());
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(client.diagnosticsByUri.get(secondUri).getDiagnostics().isEmpty());
  }

  @Test
  void completesMembersForTheDeclaredContainerType() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    String uri = "file:///completion.norm";
    String text = "Void main() { List<Integer> values = List<Integer>() values. }";
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
    CompletionParams params = new CompletionParams();
    params.setTextDocument(new TextDocumentIdentifier(uri));
    params.setPosition(new Position(0, text.indexOf("values.") + "values.".length()));

    List<CompletionItem> items = server.getTextDocumentService().completion(params).get().getLeft();

    assertTrue(items.stream().anyMatch(item -> item.getLabel().equals("add")));
    assertTrue(items.stream().anyMatch(item -> item.getLabel().equals("removeAt")));
    assertTrue(items.stream().noneMatch(item -> item.getLabel().equals("push")));
  }

  @Test
  void servesSignatureHelpForIncompleteCalls() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    String uri = "file:///signature.norm";
    String text = "Void consume(String value, Integer count) {} Void main() { consume(";
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));

    var help =
        server
            .getTextDocumentService()
            .signatureHelp(
                new SignatureHelpParams(
                    new TextDocumentIdentifier(uri), new Position(0, text.length())))
            .get();

    assertEquals(
        "Void consume(String value, Integer count)", help.getSignatures().getFirst().getLabel());
    assertEquals(0, help.getActiveParameter());
    assertEquals(
        List.of("(", ","),
        server
            .initialize(new org.eclipse.lsp4j.InitializeParams())
            .get()
            .getCapabilities()
            .getSignatureHelpProvider()
            .getTriggerCharacters());
  }

  @Test
  void preservesSemanticCompletionRankingInTheProtocol() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    String uri = "file:///ranked-completion.norm";
    String text =
        "Void main() { String label = \"ready\" Integer count = 1 String result = label }";
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
    int offset = text.lastIndexOf("label");
    CompletionParams params = new CompletionParams();
    params.setTextDocument(new TextDocumentIdentifier(uri));
    params.setPosition(new Position(0, offset));

    List<CompletionItem> items = server.getTextDocumentService().completion(params).get().getLeft();
    CompletionItem label =
        items.stream().filter(item -> item.getLabel().equals("label")).findFirst().orElseThrow();
    CompletionItem count =
        items.stream().filter(item -> item.getLabel().equals("count")).findFirst().orElseThrow();

    assertTrue(label.getSortText().compareTo(count.getSortText()) < 0);
    assertTrue(label.getPreselect());
    assertEquals("label", label.getFilterText());
  }

  @Test
  void servesReadOnlyStandardLibrarySources() throws Exception {
    LanguageServer server = server();

    String source = server.source("stdlib:/std/math/integer.norm").get();

    assertTrue(source.contains("Integer clamp"));
  }

  @Test
  void analyzesStandardLibraryVirtualDocumentsWithoutMakingThemEditable() throws Exception {
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);
    String uri = "stdlib:/std/math/integer.norm";
    String source = server.source(uri).get();
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, source)));
    List<String> lines = source.lines().toList();
    int line =
        java.util.stream.IntStream.range(0, lines.size())
            .filter(index -> lines.get(index).contains("Integer max("))
            .findFirst()
            .orElseThrow();
    Position position = new Position(line, lines.get(line).indexOf("max"));

    var hover =
        server
            .getTextDocumentService()
            .hover(new org.eclipse.lsp4j.HoverParams(new TextDocumentIdentifier(uri), position))
            .get();
    var rename =
        server
            .getTextDocumentService()
            .rename(new RenameParams(new TextDocumentIdentifier(uri), position, "maximum"))
            .get();

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(client.diagnostics.getDiagnostics().isEmpty());
    assertNotNull(hover);
    assertTrue(hover.getContents().getRight().getValue().contains("Integer max"));
    assertNull(rename);
  }

  @Test
  void analyzesEditableStandardLibrarySourcesAsPreludeOverlays() throws Exception {
    Path root = temporaryDirectory.resolve("norm/stdlib");
    Path module = root.resolve("std/module.norm");
    Path sourcePath = root.resolve("std/collections/sequences.norm");
    Files.createDirectories(sourcePath.getParent());
    Files.writeString(module, StandardLibrary.moduleSource().text());
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);
    String uri = sourcePath.toUri().toString();
    String source = server.source("stdlib:/std/collections/sequences.norm").get();

    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, source)));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(client.diagnostics.getDiagnostics().isEmpty());

    String invalid = source.replaceFirst("return true", "return missing");
    server
        .getTextDocumentService()
        .didChange(
            new DidChangeTextDocumentParams(
                new VersionedTextDocumentIdentifier(uri, 2),
                List.of(new TextDocumentContentChangeEvent(invalid))));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(
        client.diagnostics.getDiagnostics().stream()
            .anyMatch(diagnostic -> diagnostic.getCode().getLeft().equals("NORM-NAME-0003")));
  }

  @Test
  void navigatesToStandardLibrarySources() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    String uri = "untitled:stdlib-navigation";
    String text = "import std.math.max Void main() { printLine(max(left: 1, right: 2)) }";
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));

    var definition =
        server
            .getTextDocumentService()
            .definition(
                new DefinitionParams(
                    new TextDocumentIdentifier(uri), new Position(0, text.lastIndexOf("max"))))
            .get()
            .getLeft();

    assertEquals("stdlib", java.net.URI.create(definition.getFirst().getUri()).getScheme());
  }

  @Test
  void publishesDiagnosticsForUntitledDocuments() {
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(
                    "untitled:Untitled-1", "norm", 1, "Void main() { missing(1) }")));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertNotNull(client.diagnostics);
    assertEquals(
        "NORM-NAME-0003", client.diagnostics.getDiagnostics().getFirst().getCode().getLeft());
  }

  @Test
  void analyzesModuleDescriptors() {
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(
                    "file:///module.norm",
                    "norm",
                    1,
                    "Module module() { return module(name: \"sample\", version: 1, exports: []) }")));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertNotNull(client.diagnostics);
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertTrue(client.diagnostics.getDiagnostics().isEmpty());
  }

  @Test
  void publishesModuleDescriptorDiagnostics() {
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(
                    "file:///module.norm",
                    "norm",
                    1,
                    "Module module() { return module(name: \"sample\", version: 0, exports: []) }")));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertNotNull(client.diagnostics);
    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertEquals(1, client.diagnostics.getDiagnostics().size());
    assertEquals(
        "NORM-PROJECT-0001", client.diagnostics.getDiagnostics().getFirst().getCode().getLeft());
  }

  @Test
  void assemblesAnUnsavedModuleFromOpenDocuments() throws Exception {
    Path root = temporaryDirectory.resolve("unsaved-project");
    Path entry = root.resolve("sample/Main.norm");
    Path library = root.resolve("sample/util/Identity.norm");
    Path module = root.resolve("sample/module.norm");
    Files.createDirectories(entry.getParent());
    Files.createDirectories(library.getParent());
    String entryText = "package sample import sample.util.identity Void main() { identity(1) }";
    String libraryText =
        "package sample.util public Integer identity(Integer value) { return value }";
    String moduleText =
        "Module module() { return module(name: \"sample\", version: 1, exports: [\"util.Identity\"]) }";
    LanguageServer server = server();
    server.connect(new RecordingClient());

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(entry.toUri().toString(), "norm", 1, entryText)));
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(library.toUri().toString(), "norm", 1, libraryText)));
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(module.toUri().toString(), "norm", 1, moduleText)));

    List<? extends org.eclipse.lsp4j.Location> definitions =
        server
            .getTextDocumentService()
            .definition(
                new DefinitionParams(
                    new TextDocumentIdentifier(entry.toUri().toString()),
                    positionOfLast(entryText, "identity")))
            .get()
            .getLeft();

    assertEquals(1, definitions.size());
    assertEquals(library, Path.of(java.net.URI.create(definitions.getFirst().getUri())));
  }

  @Test
  void treatsPackageSourceNamedModuleNormAsAProjectDocument() throws Exception {
    Path root = temporaryDirectory.resolve("package-module-source");
    Path source = root.resolve("sample/internal/module.norm");
    Path library = root.resolve("sample/util/Identity.norm");
    Files.createDirectories(source.getParent());
    Files.createDirectories(library.getParent());
    Files.writeString(
        root.resolve("sample/module.norm"),
        "Module module() { return module(name: \"sample\", version: 1, exports: [\"util.Identity\"]) }");
    Files.writeString(
        library, "package sample.util public Integer identity(Integer value) { return value }");
    String sourceText =
        "package sample.internal import sample.util.identity Integer value() { return identity(1) }";
    Files.writeString(source, sourceText);
    LanguageServer server = server();
    server.connect(new RecordingClient());

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(source.toUri().toString(), "norm", 1, sourceText)));
    List<? extends org.eclipse.lsp4j.Location> definitions =
        server
            .getTextDocumentService()
            .definition(
                new DefinitionParams(
                    new TextDocumentIdentifier(source.toUri().toString()),
                    positionOfLast(sourceText, "identity")))
            .get()
            .getLeft();

    assertEquals(1, definitions.size());
    assertEquals(library, Path.of(java.net.URI.create(definitions.getFirst().getUri())));
  }

  @Test
  void exposesDefinitionReferencesAndRenameFromSemanticBindings() throws Exception {
    LanguageServer server = server();
    server.connect(new RecordingClient());
    String uri = "file:///navigation.norm";
    String text = "Void main() { Integer value = 1 printLine(value) }";
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
    Position position = new Position(0, text.indexOf("value)"));
    TextDocumentIdentifier document = new TextDocumentIdentifier(uri);

    var definition =
        server
            .getTextDocumentService()
            .definition(new DefinitionParams(document, position))
            .get()
            .getLeft();
    var referenceParams = new ReferenceParams(document, position, new ReferenceContext(true));
    var references = server.getTextDocumentService().references(referenceParams).get();
    var rename =
        server
            .getTextDocumentService()
            .rename(new RenameParams(document, position, "result"))
            .get();

    assertEquals(text.indexOf("value"), definition.getFirst().getRange().getStart().getCharacter());
    assertEquals(2, references.size());
    assertEquals(2, rename.getChanges().get(uri).size());
  }

  @Test
  void navigatesAndRenamesAcrossProjectFiles() throws Exception {
    Path root = temporaryDirectory.resolve("project");
    Path library = root.resolve("sample/util/Identity.norm");
    Path entry = root.resolve("sample/Main.norm");
    Files.createDirectories(library.getParent());
    Files.createDirectories(entry.getParent());
    Files.writeString(
        root.resolve("sample/module.norm"),
        "Module module() { return module(name: \"sample\", version: 1, exports: [\"util.Identity\"]) }");
    Files.writeString(
        library,
        "package sample.util\n\n"
            + "public class Box<T> {\n  T value\n}\n\n"
            + "private T preserve<T>(T value) {\n  return value\n}\n\n"
            + "public T identity<T>(T value) {\n  return preserve(value)\n}\n");
    String text =
        "package sample\n\n"
            + "import sample.util.Box\n"
            + "import sample.util.identity\n\n"
            + "Void main() {\n"
            + "  Box<List<Integer>> box = Box<List<Integer>>(value: List<Integer>())\n"
            + "  box.value.add(9)\n"
            + "  printLine(identity(value: box.value[0]))\n"
            + "}\n";
    Files.writeString(entry, text);
    String uri = entry.toUri().toString();
    if (File.separatorChar == '\\') {
      String path = entry.toUri().getPath();
      uri = "file:///" + Character.toLowerCase(path.charAt(1)) + "%3A" + path.substring(3);
    }
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem("untitled:project-peer", "norm", 1, "Void main() {}")));
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, text)));
    Position position = positionOfLast(text, "identity");
    TextDocumentIdentifier document = new TextDocumentIdentifier(uri);

    var definition =
        server
            .getTextDocumentService()
            .definition(new DefinitionParams(document, position))
            .get()
            .getLeft();
    var rename =
        server
            .getTextDocumentService()
            .rename(new RenameParams(document, position, "preserveValue"))
            .get();

    String libraryUri = definition.getFirst().getUri();
    String entryUri = uri;
    assertEquals(library, Path.of(java.net.URI.create(libraryUri)));
    assertEquals(2, rename.getChanges().get(uri).size());
    assertEquals(1, rename.getChanges().get(libraryUri).size());

    String libraryText = Files.readString(library);
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(libraryUri, "norm", 1, libraryText)));
    Position declaration = new Position(10, "public T ".length());
    var declarationReferences =
        server
            .getTextDocumentService()
            .references(
                new ReferenceParams(
                    new TextDocumentIdentifier(libraryUri),
                    declaration,
                    new ReferenceContext(true)))
            .get();
    var declarationRename =
        server
            .getTextDocumentService()
            .rename(
                new RenameParams(
                    new TextDocumentIdentifier(libraryUri), declaration, "mapIdentity"))
            .get();

    assertTrue(
        declarationReferences.stream().anyMatch(location -> location.getUri().equals(entryUri)));
    assertEquals(2, declarationRename.getChanges().get(uri).size());
  }

  @Test
  void navigatesToSnapshotSourcesThatAreNotBackedByFiles() throws Exception {
    ProjectFixture fixture = projectFixture();
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, fixture.entryText())));
    ((DocumentService) server.getTextDocumentService()).settled().join();
    Files.delete(fixture.library());

    List<? extends org.eclipse.lsp4j.Location> definitions = definition(server, fixture);

    assertEquals(1, definitions.size());
    String virtualUri = definitions.getFirst().getUri();
    assertEquals("norm-source", java.net.URI.create(virtualUri).getScheme());
    assertEquals(
        positionOfLast(fixture.libraryText(), "identity"),
        definitions.getFirst().getRange().getStart());
    String virtualSource = server.source(virtualUri).get();
    assertEquals(fixture.libraryText(), virtualSource);

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(virtualUri, "norm", 1, virtualSource)));
    var hover =
        server
            .getTextDocumentService()
            .hover(
                new org.eclipse.lsp4j.HoverParams(
                    new TextDocumentIdentifier(virtualUri),
                    definitions.getFirst().getRange().getStart()))
            .get();

    assertNotNull(hover);
    assertTrue(hover.getContents().getRight().getValue().contains("T identity<T>(T value)"));
  }

  @Test
  void serializesConcurrentDocumentOpensIntoOneProjectSnapshot() throws Exception {
    ProjectFixture fixture = projectFixture();
    LanguageServer server = server();
    server.connect(new RecordingClient());

    CompletableFuture<Void> entry =
        CompletableFuture.runAsync(() ->
            server
                .getTextDocumentService()
                .didOpen(
                    new DidOpenTextDocumentParams(
                        new TextDocumentItem(fixture.entryUri(), "norm", 1, fixture.entryText()))));
    CompletableFuture<Void> library =
        CompletableFuture.runAsync(() ->
            server
                .getTextDocumentService()
                .didOpen(
                    new DidOpenTextDocumentParams(
                        new TextDocumentItem(
                            fixture.libraryUri(), "norm", 1, fixture.libraryText()))));
    CompletableFuture.allOf(entry, library).get();

    assertEquals(fixture.libraryUri(), definition(server, fixture).getFirst().getUri());
  }

  @Test
  void closingAnUnsavedDependencyRestoresTheDiskProject() throws Exception {
    ProjectFixture fixture = projectFixture();
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, fixture.entryText())));
    String changedLibrary = fixture.libraryText().replace("identity<T>", "other<T>");
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.libraryUri(), "norm", 1, changedLibrary)));

    assertTrue(definition(server, fixture).isEmpty());

    server
        .getTextDocumentService()
        .didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(fixture.libraryUri())));

    assertEquals(1, definition(server, fixture).size());
  }

  @Test
  void refreshesOpenProjectsWhenAnUnopenedDependencyChangesOnDisk() throws Exception {
    ProjectFixture fixture = projectFixture();
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, fixture.entryText())));
    assertEquals(1, definition(server, fixture).size());

    Files.writeString(fixture.library(), fixture.libraryText().replace("identity<T>", "other<T>"));
    server
        .getWorkspaceService()
        .didChangeWatchedFiles(
            new DidChangeWatchedFilesParams(
                List.of(new FileEvent(fixture.libraryUri(), FileChangeType.Changed))));

    assertTrue(definition(server, fixture).isEmpty());
  }

  @Test
  void reportsProjectLoadingFailuresInsteadOfFallingBackSilently() throws Exception {
    ProjectFixture fixture = projectFixture();
    Files.writeString(
        fixture.root().resolve("sample/module.norm"),
        "Module module() { return module(name: \"sample\", version: 0, exports: [\"util.Identity\"]) }");
    LanguageServer server = server();
    RecordingClient client = new RecordingClient();
    server.connect(client);

    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, fixture.entryText())));

    ((DocumentService) server.getTextDocumentService()).settled().join();
    assertEquals(1, client.diagnostics.getDiagnostics().size());
    assertEquals(
        "NORM-PROJECT-0001", client.diagnostics.getDiagnostics().getFirst().getCode().getLeft());
  }

  @Test
  void completesExportedSymbolsWithImportEdits() throws Exception {
    ProjectFixture fixture = projectFixture();
    String text = "package sample\n\nVoid main() { iden }\n";
    Files.writeString(fixture.entry(), text);
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, text)));
    CompletionParams params = new CompletionParams();
    params.setTextDocument(new TextDocumentIdentifier(fixture.entryUri()));
    params.setPosition(new Position(2, "Void main() { iden".length()));

    CompletionItem identity =
        server.getTextDocumentService().completion(params).get().getLeft().stream()
            .filter(item -> item.getLabel().equals("identity"))
            .findFirst()
            .orElseThrow();

    assertEquals(1, identity.getAdditionalTextEdits().size());
    assertEquals(
        "\n\nimport sample.util.identity",
        identity.getAdditionalTextEdits().getFirst().getNewText());
    var primaryEdit = identity.getTextEdit().getLeft();
    assertEquals("identity(${1:value})", primaryEdit.getNewText());
    assertEquals(new Position(2, "Void main() { ".length()), primaryEdit.getRange().getStart());
    assertEquals(new Position(2, "Void main() { iden".length()), primaryEdit.getRange().getEnd());
  }

  @Test
  void completesExpectedValuesInIncompleteProjectCalls() throws Exception {
    ProjectFixture fixture = projectFixture();
    String body =
        "Void consume(String value, Integer count) {} Void main() { "
            + "String label = \"ready\" Integer count = 1 consume(";
    String text = "package sample\n\n" + body;
    Files.writeString(fixture.entry(), text);
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, text)));
    CompletionParams params = new CompletionParams();
    params.setTextDocument(new TextDocumentIdentifier(fixture.entryUri()));
    params.setPosition(new Position(2, body.length()));

    List<String> labels =
        server.getTextDocumentService().completion(params).get().getLeft().stream()
            .map(CompletionItem::getLabel)
            .toList();

    assertTrue(labels.containsAll(List.of("label", "count")), labels.toString());
    assertTrue(labels.indexOf("label") < labels.indexOf("count"));
  }

  @Test
  void completesImportedGenericFieldMembersAfterAnIncompleteEdit() throws Exception {
    Path root = temporaryDirectory.resolve("generic-member-" + System.nanoTime());
    Path library = root.resolve("sample/util/Box.norm");
    Path entry = root.resolve("sample/Main.norm");
    Files.createDirectories(library.getParent());
    Files.createDirectories(entry.getParent());
    Files.writeString(
        root.resolve("sample/module.norm"),
        "Module module() { return module(name: \"sample\", version: 1, exports: [\"util.Box\"]) }");
    Files.writeString(library, "package sample.util public class Box<T> { T value }");
    String complete =
        "package sample import sample.util.Box Void main() { "
            + "Box<List<Integer>> box = Box<List<Integer>>(value: List<Integer>()) box.value.add(9) }";
    String incomplete = complete.replace("add(9)", "");
    Files.writeString(entry, complete);
    String uri = entry.toUri().toString();
    int offset = incomplete.indexOf("box.value.") + "box.value.".length();
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "norm", 1, complete)));
    server
        .getTextDocumentService()
        .didChange(
            new DidChangeTextDocumentParams(
                new VersionedTextDocumentIdentifier(uri, 2),
                List.of(new TextDocumentContentChangeEvent(incomplete))));
    CompletionParams params = new CompletionParams();
    params.setTextDocument(new TextDocumentIdentifier(uri));
    params.setPosition(new Position(0, offset));

    List<String> labels =
        server.getTextDocumentService().completion(params).get().getLeft().stream()
            .map(CompletionItem::getLabel)
            .toList();

    assertTrue(labels.containsAll(List.of("add", "size", "removeAt")), labels.toString());
  }

  @Test
  void renamesImportAliasesWithoutChangingTheirTargetDeclaration() throws Exception {
    ProjectFixture fixture = projectFixture();
    String entryText = fixture.entryText().replace("identity\n", "identity as localIdentity\n");
    entryText = entryText.replace("identity(1)", "localIdentity(1)");
    Files.writeString(fixture.entry(), entryText);
    LanguageServer server = server();
    server.connect(new RecordingClient());
    server
        .getTextDocumentService()
        .didOpen(
            new DidOpenTextDocumentParams(
                new TextDocumentItem(fixture.entryUri(), "norm", 1, entryText)));
    Position use = positionOfLast(entryText, "localIdentity");

    var definition =
        server
            .getTextDocumentService()
            .definition(new DefinitionParams(new TextDocumentIdentifier(fixture.entryUri()), use))
            .get()
            .getLeft();
    var rename =
        server
            .getTextDocumentService()
            .rename(
                new RenameParams(
                    new TextDocumentIdentifier(fixture.entryUri()), use, "mappedIdentity"))
            .get();

    assertEquals(fixture.library(), Path.of(java.net.URI.create(definition.getFirst().getUri())));
    assertEquals(2, rename.getChanges().get(fixture.entryUri()).size());
    assertTrue(!rename.getChanges().containsKey(fixture.libraryUri()));
  }

  private ProjectFixture projectFixture() throws Exception {
    Path root = temporaryDirectory.resolve("session-" + System.nanoTime());
    Path library = root.resolve("sample/util/Identity.norm");
    Path entry = root.resolve("sample/Main.norm");
    Files.createDirectories(library.getParent());
    Files.createDirectories(entry.getParent());
    Files.writeString(
        root.resolve("sample/module.norm"),
        "Module module() { return module(name: \"sample\", version: 1, exports: [\"util.Identity\"]) }");
    String libraryText =
        "package sample.util\n\n" + "public T identity<T>(T value) {\n  return value\n}\n";
    String entryText =
        "package sample\n\n"
            + "import sample.util.identity\n\n"
            + "Void main() {\n  printLine(identity(1))\n}\n";
    Files.writeString(library, libraryText);
    Files.writeString(entry, entryText);
    return new ProjectFixture(
        root,
        library,
        entry,
        library.toUri().toString(),
        entry.toUri().toString(),
        libraryText,
        entryText);
  }

  private static List<? extends org.eclipse.lsp4j.Location> definition(
      LanguageServer server, ProjectFixture fixture) throws Exception {
    return server
        .getTextDocumentService()
        .definition(
            new DefinitionParams(
                new TextDocumentIdentifier(fixture.entryUri()),
                positionOfLast(fixture.entryText(), "identity")))
        .get()
        .getLeft();
  }

  private static Position positionOfLast(String source, String symbol) {
    int offset = source.lastIndexOf(symbol);
    if (offset < 0) {
      throw new IllegalArgumentException("symbol is absent from source: " + symbol);
    }
    int line = 0;
    int lineStart = 0;
    for (int index = 0; index < offset; index++) {
      if (source.charAt(index) == '\n') {
        line++;
        lineStart = index + 1;
      }
    }
    return new Position(line, offset - lineStart);
  }

  private record ProjectFixture(
      Path root,
      Path library,
      Path entry,
      String libraryUri,
      String entryUri,
      String libraryText,
      String entryText) {}

  private static final class RecordingClient implements LanguageClient {
    private volatile PublishDiagnosticsParams diagnostics;
    private final Map<String, PublishDiagnosticsParams> diagnosticsByUri =
        new java.util.concurrent.ConcurrentHashMap<>();

    private boolean rejectRegistration;
    private CompletableFuture<Void> pendingRegistration;
    private final java.util.List<MessageParams> messages =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.List<org.eclipse.lsp4j.RegistrationParams> registrations =
        new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.List<org.eclipse.lsp4j.UnregistrationParams> unregistrations =
        new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public CompletableFuture<Void> registerCapability(org.eclipse.lsp4j.RegistrationParams params) {
      registrations.add(params);
      if (rejectRegistration) {
        rejectRegistration = false;
        return CompletableFuture.failedFuture(
            new IllegalStateException("watch registration rejected"));
      }
      return pendingRegistration == null
          ? CompletableFuture.completedFuture(null)
          : pendingRegistration;
    }

    @Override
    public CompletableFuture<Void> unregisterCapability(
        org.eclipse.lsp4j.UnregistrationParams params) {
      unregistrations.add(params);
      return CompletableFuture.completedFuture(null);
    }

    @Override
    public void telemetryEvent(Object object) {}

    @Override
    public void publishDiagnostics(PublishDiagnosticsParams diagnostics) {
      this.diagnostics = diagnostics;
      diagnosticsByUri.put(diagnostics.getUri(), diagnostics);
    }

    @Override
    public void showMessage(MessageParams messageParams) {}

    @Override
    public CompletableFuture<MessageActionItem> showMessageRequest(
        ShowMessageRequestParams requestParams) {
      return CompletableFuture.completedFuture(null);
    }

    @Override
    public void logMessage(MessageParams message) {
      messages.add(message);
    }
  }
}
