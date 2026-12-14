package com.onetap.mcserver;

import org.json.JSONObject;

import java.io.File;

/**
 * Bedrock (統合版) support: Geyser + Floodgate (+ ViaVersion for version differences).
 * Only for Paper servers (they are Bukkit plugins).
 */
final class Plugins {
    static final int BEDROCK_PORT = 19132;
    static final int WEBRTC_PORT = 19133;
    private static final String GEYSER_API = "https://download.geysermc.org/v2/projects/";
    private static final String HANGAR_API = "https://hangar.papermc.io/api/v1/projects/";

    private final Installer.Listener l;
    Plugins(Installer.Listener l) { this.l = l; }

    void sync(File serverDir, boolean bedrock) {
        File plugins = new File(serverDir, "plugins");
        plugins.mkdirs();
        String[][] jars = {
                {"geyser", "Geyser-Spigot.jar"},
                {"floodgate", "floodgate-spigot.jar"},
                {"viaversion", "ViaVersion.jar"},
        };
        if (!bedrock) {
            // turn off: rename the jars so the server does not load them (settings/worlds are kept)
            for (String[] j : jars) {
                File f = new File(plugins, j[1]);
                if (f.exists()) f.renameTo(new File(plugins, j[1] + ".off"));
            }
            return;
        }
        for (String[] j : jars) {
            File off = new File(plugins, j[1] + ".off");
            if (off.exists() && !new File(plugins, j[1]).exists()) off.renameTo(new File(plugins, j[1]));
        }
        l.status("統合版対応プラグインを確認中…");
        update(plugins, "geyser", "Geyser-Spigot.jar", true);
        update(plugins, "floodgate", "floodgate-spigot.jar", true);
        update(plugins, "viaversion", "ViaVersion.jar", false);
        writeGeyserConfig(new File(plugins, "Geyser-Spigot/config.yml"));
    }

    /**
     * 新しい版が出ていればダウンロードする。配布元 API が出しているハッシュと照合し、
     * 合ったものだけを plugins フォルダに置く。
     * ネットにつながらない・照合に失敗したときは、前から置いてある jar をそのまま使う。
     */
    private void update(File plugins, String id, String jarName, boolean geyserProject) {
        File jar = new File(plugins, jarName);
        File marker = new File(plugins, "." + id + "-build");
        try {
            String build, url;
            Net.Checksum sum;
            if (geyserProject) {
                // GeyserMC のダウンロード API: downloads.spigot.sha256 にハッシュが載っている
                JSONObject b = Net.getJson(GEYSER_API + id + "/versions/latest/builds/latest");
                build = b.getString("version") + "-" + b.getInt("build");
                url = GEYSER_API + id + "/versions/" + b.getString("version") + "/builds/" + b.getInt("build") + "/downloads/spigot";
                sum = Net.Checksum.sha256(b.getJSONObject("downloads").getJSONObject("spigot").getString("sha256"), -1);
            } else {
                // Hangar（PaperMC のプラグイン配布所）: downloads.PAPER.fileInfo に sha256 とサイズが載っている
                build = Net.getText(HANGAR_API + "ViaVersion/latestrelease").trim();
                JSONObject info = Net.getJson(HANGAR_API + "ViaVersion/versions/" + build)
                        .getJSONObject("downloads").getJSONObject("PAPER");
                JSONObject file = info.getJSONObject("fileInfo");
                String direct = info.optString("downloadUrl", "");
                url = !direct.isEmpty() && !"null".equals(direct) ? direct
                        : HANGAR_API + "ViaVersion/versions/" + build + "/PAPER/download";
                sum = Net.Checksum.sha256(file.getString("sha256Hash"), file.optLong("sizeBytes", -1));
            }
            String have = marker.exists() ? Installer.read(marker).trim() : "";
            if (jar.isFile() && build.equals(have)) return;
            l.status(jarName + " をダウンロード中…");
            l.log("[plugin] " + jarName + " " + build);
            Net.download(url, jar, l::progress, sum); // 照合が通ったときだけ jar が置き換わる
            l.log("[plugin] ✓ " + jarName + " のハッシュが一致しました");
            Installer.write(marker, build);           // 完了の目印は照合の後に書く
        } catch (Exception e) {
            l.log("[plugin] " + jarName + " の取得に失敗: " + e.getMessage() + (jar.isFile() ? "（前のものを使います）" : ""));
        }
    }

    /**
     * Writes only the settings we need before Geyser's first start; Geyser fills in the rest.
     * transport "both": new NetherNet clients and classic RakNet (LAN list / older clients) can join.
     * auth-type floodgate: Bedrock players join without a Java account.
     */
    private void writeGeyserConfig(File cfg) {
        if (cfg.exists()) return; // keep the user's own edits
        cfg.getParentFile().mkdirs();
        try {
            Installer.write(cfg, "bedrock:\n"
                    + "  port: " + BEDROCK_PORT + "\n"
                    + "  webrtc-port: " + WEBRTC_PORT + "\n"
                    + "  transport: both\n"
                    + "java:\n"
                    + "  auth-type: floodgate\n"
                    + "motd:\n"
                    + "  passthrough-motd: true\n");
        } catch (Exception e) {
            l.log("[plugin] Geyser設定の作成に失敗: " + e.getMessage());
        }
    }
}
