package cn.oleda.find.localflight;

import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Detects an independently installed Baritone so Oleda never starts a second
 * movement controller while that instance is pathing.
 */
final class BaritoneCoexistence {

    private static volatile BooleanSupplier externalProbe;

    private BaritoneCoexistence() {
    }

    static boolean externalPathing() {
        if (!hasExternalBaritoneMod()) return false;
        BooleanSupplier probe = externalProbe;
        if (probe == null) {
            synchronized (BaritoneCoexistence.class) {
                probe = externalProbe;
                if (probe == null) {
                    probe = createReflectiveProbe();
                    externalProbe = probe;
                }
            }
        }
        return externalPathing(true, probe);
    }

    static boolean externalPathing(boolean conflictingModLoaded, BooleanSupplier probe) {
        if (!conflictingModLoaded || probe == null) return false;
        try {
            return probe.getAsBoolean();
        } catch (Throwable ignored) {
            // Compatibility must fail open: a broken external bridge may not
            // permanently disable Oleda's own navigation.
            return false;
        }
    }

    private static boolean hasExternalBaritoneMod() {
        FabricLoader loader = FabricLoader.getInstance();
        return loader.isModLoaded("baritone") || loader.isModLoaded("baritone-meteor");
    }

    private static BooleanSupplier createReflectiveProbe() {
        try {
            ClassLoader loader = BaritoneCoexistence.class.getClassLoader();
            // Keep this split so Shadow's Baritone relocation cannot rewrite the
            // external class name into Oleda's private relocated namespace.
            String apiName = String.join(".", "baritone", "api", "BaritoneAPI");
            String providerName = String.join(".", "baritone", "api", "IBaritoneProvider");
            String baritoneName = String.join(".", "baritone", "api", "IBaritone");
            String pathingName = String.join(".", "baritone", "api", "behavior", "IPathingBehavior");
            String processName = String.join(".", "baritone", "api", "process", "ICustomGoalProcess");

            Class<?> api = Class.forName(apiName, true, loader);
            Class<?> provider = Class.forName(providerName, false, loader);
            Class<?> baritone = Class.forName(baritoneName, false, loader);
            Class<?> pathing = Class.forName(pathingName, false, loader);
            Class<?> process = Class.forName(processName, false, loader);

            Method getProvider = api.getMethod("getProvider");
            Method getPrimaryBaritone = provider.getMethod("getPrimaryBaritone");
            Method getPathingBehavior = baritone.getMethod("getPathingBehavior");
            Method getCustomGoalProcess = baritone.getMethod("getCustomGoalProcess");
            Method isPathing = pathing.getMethod("isPathing");
            Method hasPath = pathing.getMethod("hasPath");
            Method getInProgress = pathing.getMethod("getInProgress");
            Method isActive = process.getMethod("isActive");

            return () -> {
                try {
                    Object providerInstance = getProvider.invoke(null);
                    if (providerInstance == null) return false;
                    Object baritoneInstance = getPrimaryBaritone.invoke(providerInstance);
                    if (baritoneInstance == null) return false;

                    Object pathingInstance = getPathingBehavior.invoke(baritoneInstance);
                    if (pathingInstance != null) {
                        if ((boolean) isPathing.invoke(pathingInstance)) return true;
                        if ((boolean) hasPath.invoke(pathingInstance)) return true;
                        Object inProgress = getInProgress.invoke(pathingInstance);
                        if (inProgress instanceof Optional<?> optional && optional.isPresent()) return true;
                    }

                    Object processInstance = getCustomGoalProcess.invoke(baritoneInstance);
                    return processInstance != null && (boolean) isActive.invoke(processInstance);
                } catch (Throwable ignored) {
                    return false;
                }
            };
        } catch (Throwable ignored) {
            return () -> false;
        }
    }
}
