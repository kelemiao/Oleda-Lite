package baritone.launch.mixins;

import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class BaritoneMixinCompatibilityTest {

    @Test
    void minecraftMixinDoesNotClaimAnExclusiveRedirect() {
        assertNoExclusiveRedirects(MixinMinecraft.class);
    }

    @Test
    void livingEntityMixinDoesNotClaimAnExclusiveRedirect() {
        assertNoExclusiveRedirects(MixinLivingEntity.class);
    }

    private static void assertNoExclusiveRedirects(Class<?> mixinClass) {
        List<String> redirects = Arrays.stream(mixinClass.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Redirect.class))
                .map(BaritoneMixinCompatibilityTest::describe)
                .toList();
        assertTrue(
                redirects.isEmpty(),
                () -> mixinClass.getSimpleName() + " must not claim exclusive redirects: " + redirects
        );
    }

    private static String describe(Method method) {
        Redirect redirect = method.getAnnotation(Redirect.class);
        return method.getName() + " -> " + redirect.method() + " @ " + redirect.at();
    }
}
