package cn.oleda.find;

/**
 * 给「打开这个 jar 想看看里面是什么」的人看的一块牌子。
 *
 * <p>发布包从 2026-12 起不再混淆（{@code gradlew build} 的明文内包就是发布物）。这个类原来为
 * 混淆管线开的几处豁免（ProGuard keep / 字符串加密跳过 / 明文中文不变式豁免）已经随管线一起移除；
 * 牌子本身保留：正文是作者列表和联系方式，反编译这个 jar 的人第一眼能看到它。
 *
 * <b>不要往这个类里放第二样东西。</b>
 */
public final class Notice {

    private Notice() {
    }

    /**
     * 牌子正文。
     *
     * <p>措辞：先列作者（发布包已经不混淆，原来那句「做了轻度防反编译」不再属实，2026-12-12 换成作者列表；
     * 名单与 fabric.mod.json 的 authors 一致，改了那边记得同步这里），再给出路（联系作者 / 等开源版），
     * 最后说明普通用户可以忽略。
     */
    public static final String TEXT =
            "欧乐达 Oleda · 作者：kelemiao、HayComrade、sd_dt、k1nse_、ChuLucas_\n"
          + "· 如果你是来学习或做二次开发的：可以先找 可乐猫 聊聊，或者等开源版。\n"
          + "· 如果你只是想正常使用这个模组：这条提示可以直接忽略。";

    /** 版本号，方便有人拿旧版本找来时对得上。跟随构建版本自动取值(2026-09-19 起,此前写死 1.0.0 会过期)。 */
    public static final String VERSION = resolveVersion();

    private static String resolveVersion() {
        try {
            var loader = net.fabricmc.loader.api.FabricLoader.getInstance();
            String gameVersion = loader.getModContainer("minecraft")
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("dev");
            String loaderVersion = loader
                    .getModContainer("oleda")
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("dev");
            return displayVersion(gameVersion, loaderVersion);
        } catch (Throwable t) {
            return "Oleda dev dev";
        }
    }

    static String displayVersion(String gameVersion, String loaderVersion) {
        return "Oleda " + gameVersion + " " + loaderVersion;
    }

    /** 启动时打一行到日志 —— 让「看日志的人」也能看到这块牌子，而不只是反编译的人。 */
    public static void print() {
        System.out.println("[Oleda] " + VERSION);
        System.out.println("[Oleda] " + TEXT.replace("\n", "\n[Oleda] "));
    }
}
