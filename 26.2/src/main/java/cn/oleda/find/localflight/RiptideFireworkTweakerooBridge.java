package cn.oleda.find.localflight;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Optional Tweakeroo bridge. No compile-time dependency and no failure when the
 * mod or a future version changes its config implementation.
 */
final class RiptideFireworkTweakerooBridge {
    private static Field permanentSprintField;
    private static Method booleanValue;
    private static boolean resolved;

    private RiptideFireworkTweakerooBridge() {
    }

    static boolean permanentSprintEnabled() {
        resolve();
        if (permanentSprintField == null || booleanValue == null) {
            return false;
        }
        try {
            Object toggle = permanentSprintField.get(null);
            return Boolean.TRUE.equals(booleanValue.invoke(toggle));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            permanentSprintField = null;
            booleanValue = null;
            resolved = true;
            return false;
        }
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;
        try {
            Class<?> config = Class.forName("fi.dy.masa.tweakeroo.config.FeatureToggle");
            Field field = config.getField("TWEAK_PERMANENT_SPRINT");
            Object toggle = field.get(null);
            Method method = toggle.getClass().getMethod("getBooleanValue");
            permanentSprintField = field;
            booleanValue = method;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            permanentSprintField = null;
            booleanValue = null;
        }
    }
}
