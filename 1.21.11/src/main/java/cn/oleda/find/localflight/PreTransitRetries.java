package cn.oleda.find.localflight;

import cn.oleda.find.town.TownTransitPlanner;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Per-flight exclusions: retry confirmed failures, never duplicate an uncertain relay dispatch. */
final class PreTransitRetries {
    private final int limit;
    private final Set<String> failed = new LinkedHashSet<>();

    PreTransitRetries(int limit) { this.limit = limit; }

    boolean failed(String command, boolean confirmed) {
        if (!confirmed) return false;
        failed.add(command);
        return failed.size() < limit;
    }

    int failures() { return failed.size(); }
    void clear() { failed.clear(); }

    List<TownTransitPlanner.Candidate> remaining(List<TownTransitPlanner.Candidate> candidates) {
        if (failed.size() >= limit) return List.of();
        return candidates.stream().filter(c -> !failed.contains(c.command())).toList();
    }
}
