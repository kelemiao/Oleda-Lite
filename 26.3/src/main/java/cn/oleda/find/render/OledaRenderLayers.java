package cn.oleda.find.render;

import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;

/** Olela-tools 风格的无深度测试线层，确保追踪线穿透方块可见。 */
public final class OledaRenderLayers {
    private OledaRenderLayers() {}

    private static RenderPipeline createLinePipeline() {
        var builder = RenderPipeline.builder()
            .withLocation("pipeline/olela_finder_lines")
            .withVertexShader(RenderPipelines.LINES.getShaders().get(
                    com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX))
            .withFragmentShader(RenderPipelines.LINES.getShaders().get(
                    com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT))
            .withVertexBinding(0, RenderPipelines.LINES.getVertexFormatBinding(0))
            .withPrimitiveTopology(RenderPipelines.LINES.getPrimitiveTopology())
            .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
            .withCull(false);
        // 26.2 shaders use bind groups, including DynamicTransforms and Projection.
        // Copying only shader/vertex names leaves their matrices unbound and produces no line.
        RenderPipelines.LINES.getBindGroupLayouts().forEach(builder::withBindGroupLayout);
        return builder.build();
    }

    private static final RenderPipeline ESP_LINES_PIPELINE = createLinePipeline();

    public static final RenderType ESP_LINES = RenderType.create(
            "olela_finder_lines", RenderSetup.builder(ESP_LINES_PIPELINE).createRenderSetup());
}
