package cn.oleda.find.render;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderSetup;

/** Olela-tools 风格的无深度测试线层，确保追踪线穿透方块可见。 */
public final class OledaRenderLayers {
    private OledaRenderLayers() {}

    private static final RenderPipeline ESP_LINES_PIPELINE = RenderPipeline
            .builder(RenderPipelines.LINES_SNIPPET)
            .withLocation("pipeline/olela_finder_lines")
            .withVertexFormat(RenderPipelines.LINES.getVertexFormat(), RenderPipelines.LINES.getVertexFormatMode())
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withCull(false)
            .withBlend(BlendFunction.TRANSLUCENT)
            .build();

    public static final RenderType ESP_LINES = RenderType.create(
            "olela_finder_lines", RenderSetup.builder(ESP_LINES_PIPELINE).createRenderSetup());
}
