package dev.w0fv1.norm.jvm;

import dev.w0fv1.norm.value.DirectedGraphComponents;
import java.lang.module.ModuleReference;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

record JavaLinkageLayout(
    List<Node> nodes,
    Map<String, Integer> owners,
    List<List<Integer>> components,
    List<Set<Integer>> edges) {
  static List<List<Integer>> components(List<? extends Set<Integer>> edges) {
    var dependencies =
        edges.stream()
            .map(targets -> targets.stream().mapToInt(Integer::intValue).sorted().toArray())
            .toList();
    return DirectedGraphComponents.compute(dependencies, ignored -> true, () -> {});
  }

  record Node(Path path, Set<String> classes, String content, List<ModuleReference> modules) {}
}
