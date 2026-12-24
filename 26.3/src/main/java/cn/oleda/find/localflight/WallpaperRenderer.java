package cn.oleda.find.localflight;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;

/** One cover/UV path shared by the real loading screen and its preview. */
public final class WallpaperRenderer {
	private WallpaperRenderer() {}
	public static void drawCover(GuiGraphicsExtractor graphics, WallpaperService.Wallpaper activeWall,
		int sw, int sh, int color) {
		if (activeWall == null || activeWall.width() <= 0 || activeWall.height() <= 0 || sw <= 0 || sh <= 0) return;
		float imgW = activeWall.width(), imgH = activeWall.height();
		float targetAspect = sw / (float) sh;
		float sampleW, sampleH, u0, v0;
		if (imgW / imgH > targetAspect) {
			sampleH = imgH;
			sampleW = imgH * targetAspect;
			u0 = (imgW - sampleW) / 2f;
			v0 = 0f;
		} else {
			sampleW = imgW;
			sampleH = imgW / targetAspect;
			u0 = 0f;
			v0 = (imgH - sampleH) / 2f;
		}
		int sW = Math.max(1, Math.round(sampleW)), sH = Math.max(1, Math.round(sampleH));
		graphics.pose().pushMatrix();
		graphics.pose().scale(sw / (float) sW, sh / (float) sH);
		graphics.blit(RenderPipelines.GUI_TEXTURED, activeWall.id(),
				0, 0, u0, v0, sW, sH, (int) imgW, (int) imgH, color);
		graphics.pose().popMatrix();
	}
}
