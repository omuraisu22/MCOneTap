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

    /** Downloads the newest build when it changed. Keeps the old jar if the network fails. */
    private void update(File plugins, String id, String jarName, boolean geyserProject) {
        File jar = new File(plugins, jarName);
        File marker = new File(plugins, "." + id + "-build");
        try {
            String build, url;
            if (geyserProject) {
                JSONObject b = Net.getJson(GEYSER_API + id + "/versions/latest/builds/latest");
                build = b.getString("version") + "-" + b.getInt("build");
                url = GEYSER_API + id + "/versions/" + b.getString("version") + "/builds/" + b.getInt("build") + "/downloads/spigot";
            } else {
                build = Net.getText(HANGAR_API + "ViaVersion/latestrelease").trim();
                url = HANGAR_API + "ViaVersion/versions/" + build + "/PAPER/download";
            }
            String have = marker.exists() ? Installer.read(marker).trim() : "";
            if (jar.isFile() && build.equals(have)) return;
            l.status(jarName + " をダウンロード中…");
            l.log("[plugin] " + jarName + " " + build);
            Net.download(url, jar, l::progress);
            Installer.write(marker, build);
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
