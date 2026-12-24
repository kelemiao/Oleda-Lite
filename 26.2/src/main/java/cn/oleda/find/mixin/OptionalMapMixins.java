package cn.oleda.find.mixin;

import cn.oleda.find.compat.XaeroCompatibility;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Do not load absent third-party classes, or install hooks below the verified API floor. */
public final class OptionalMapMixins implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (targetClassName.startsWith("xaero.hud.minimap.")) {
            return XaeroCompatibility.supportsWaypoints(XaeroCompatibility.installedVersion("xaerominimap"));
        }
        if (targetClassName.startsWith("xaero.map.")) {
            return XaeroCompatibility.supportsWorldMap(XaeroCompatibility.installedVersion("minecraft"),
                    XaeroCompatibility.installedVersion("xaeroworldmap"));
        }
        if (targetClassName.startsWith("com.mamiyaotaru.voxelmap.")) {
            return !XaeroCompatibility.installedVersion("voxelmap").isEmpty();
        }
        return true;
    }
    @Override public void acceptTargets(Set<String> mine, Set<String> other) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
