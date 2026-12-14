package com.onetap.mcserver;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.util.*;
import java.util.Locale;

/** Downloads a Java runtime for Android and the Minecraft server jar. */
final class Installer {
    interface Listener { void status(String msg); void progress(long done, long total); void log(String line); }

    final Context ctx;
    final Listener l;
    Installer(Context ctx, Listener l) { this.ctx = ctx; this.l = l; }

    static File jreDir(Context c) { return new File(c.getFilesDir(), "jre"); }
    static File serverDir(Context c) {
        File ext = c.getExternalFilesDir(null);
        File d = new File(ext != null ? ext : c.getFilesDir(), "server");
        d.mkdirs();
        return d;
    }

    /** Returns path to bin/java, installing JRE if needed. */
    static int installedMajor(Context c) {
        try { return Integer.parseInt(read(new File(jreDir(c), ".major")).trim()); } catch (Exception e) { return 0; }
    }

    // Termux package repository: OpenJDK built for Android (bionic). Mirrors tried in order.
    static final String[] TERMUX_MIRRORS = {
            "https://packages.termux.dev/apt/termux-main",
            "https://packages-cf.termux.dev/apt/termux-main",
            "https://grimler.se/termux/termux-main",
    };
    static final String TPREFIX = "data/data/com.termux/files/usr/";

    File ensureJre(String customUrl, int minMajor) throws Exception {
        File root = jreDir(ctx);
        File java = findJava(root);
        boolean custom = customUrl != null && !customUrl.trim().isEmpty();
        boolean layoutOk = custom || new File(root, ".layout").isFile();
        if (java != null && validJre(java) == null && layoutOk && (custom || installedMajor(ctx) >= minMajor)) return java;
        if (java != null && !layoutOk) l.log("[installer] Javaのライブラリを入れ直します");
        if (java != null && validJre(java) != null)
            l.log("[installer] 入っているJavaは使えません: " + validJre(java) + " → 取り直します");

        deleteRec(root);
        root.mkdirs();
        int major;
        String source;
        if (custom) {
            source = customUrl.trim();
            // 自分で指定したURLには照合相手のハッシュがないので、中身が本物か確かめられない
            l.log("[注意] 詳細設定で指定したJavaのURLはハッシュ照合ができません。信頼できる配布元のものだけを使ってください: " + source);
            l.status("Java をダウンロード中…(照合なし)");
            File archive = new File(ctx.getCacheDir(), source.endsWith(".gz") ? "jre.tar.gz" : "jre.tar.xz");
            Net.downloadUnverified(source, archive, l::progress);
            l.status("Java を展開中…");
            l.progress(-1, -1);
            TarExtractor.extract(archive, root);
            archive.delete();
            major = 0;
        } else {
            int[] mj = {0};
            source = installFromTermux(root, minMajor, mj);
            major = mj[0];
        }

        java = findJava(root);
        String problem = java == null ? "bin/java がありません" : validJre(java);
        if (problem != null) { deleteRec(root); throw new IOException("Javaが使えません: " + problem); }
        write(new File(root, ".major"), String.valueOf(major));
        write(new File(root, ".source"), source);
        write(new File(root, ".layout"), "2");
        File home = java.getParentFile().getParentFile();
        File[] bins = new File(home, "bin").listFiles();
        if (bins != null) for (File bf : bins) bf.setExecutable(true, false);
        File spawn = new File(home, "lib/jspawnhelper");
        if (spawn.exists()) spawn.setExecutable(true, false);
        l.log("[installer] ✓ Java OK (" + ElfInfo.read(findJli(home) != null ? findJli(home) : java) + ")");
        return java;
    }

    private static String termuxArch() {
        switch (Build.SUPPORTED_ABIS[0]) {
            case "arm64-v8a": return "aarch64";
            case "armeabi-v7a": return "arm";
            case "x86_64": return "x86_64";
            case "x86": return "i686";
            default: return "aarch64";
        }
    }

    /** Termux の Packages（索引ファイル）に書かれた、1つのパッケージの情報 */
    private static final class Pkg {
        String name, filename, sha256, depends = ""; long size = -1;
    }

    /**
     * Termux のパッケージから、OpenJDK と必要なライブラリと証明書を入れる。
     *
     * 安全のための流れ:
     *   1. 索引ファイル（Packages）を取ってくる。各パッケージの SHA256 とサイズが書いてある
     *   2. 必要な .deb を全部ダウンロードし、1つずつ索引のハッシュと照合する
     *   3. 全部の照合が通ってから展開を始める（1つでも合わなければ次のミラーでやり直し）
     *
     * この照合で防げるのは「転送中の破損」や「索引と中身が食い違う改ざん」。
     * 索引ファイル自体は HTTPS の信頼だけで受け取っているので、ミラーが丸ごと乗っ取られて
     * 索引と .deb の両方を書き換えられた場合は防げない（GPG 署名の検証まではしていない）。
     */
    private String installFromTermux(File root, int minMajor, int[] outMajor) throws Exception {
        String arch = termuxArch();
        File dlDir = new File(ctx.getCacheDir(), "termux-debs");
        Exception last = null;
        for (String mirror : TERMUX_MIRRORS) {
            // ミラーを変えるたびに、展開先とダウンロード済みのファイルを空に戻す
            deleteRec(root);
            root.mkdirs();
            deleteRec(dlDir);
            dlDir.mkdirs();
            try {
                l.status("Java の配布元を確認中…");
                String idx = Net.getText(mirror + "/dists/stable/main/binary-" + arch + "/Packages");
                Map<String, Pkg> pkgs = new HashMap<>();
                for (String block : idx.split("\n\n")) {
                    Pkg pk = new Pkg();
                    for (String line : block.split("\n")) {
                        if (line.startsWith("Package: ")) pk.name = line.substring(9).trim();
                        else if (line.startsWith("Filename: ")) pk.filename = line.substring(10).trim();
                        else if (line.startsWith("Depends: ")) pk.depends = line.substring(9).trim();
                        else if (line.startsWith("SHA256: ")) pk.sha256 = line.substring(8).trim();
                        else if (line.startsWith("Size: ")) {
                            try { pk.size = Long.parseLong(line.substring(6).trim()); } catch (NumberFormatException ignored) { }
                        }
                    }
                    if (pk.name != null && pk.filename != null) pkgs.put(pk.name, pk);
                }

                // どのパッケージを入れるか決める
                Pkg jdk = null;
                for (int v : new int[]{25, 21, 17}) {
                    if (v >= minMajor && pkgs.containsKey("openjdk-" + v)) { jdk = pkgs.get("openjdk-" + v); outMajor[0] = v; break; }
                }
                if (jdk == null) throw new IOException("Java " + minMajor + " 以上のパッケージがありません");
                final String jdkDir = TPREFIX + "lib/jvm/java-" + outMajor[0] + "-openjdk/";
                l.log("[installer] " + jdk.name + " (" + arch + ") from " + mirror);

                Set<String> libPkgs = new LinkedHashSet<>();
                Deque<String> queue = new ArrayDeque<>(Arrays.asList(
                        "libc++", "libandroid-spawn", "zlib", "libiconv", "libjpeg-turbo", "littlecms"));
                Set<String> skip = new HashSet<>(Arrays.asList("ca-certificates-java", "ca-certificates", "alsa-plugins",
                        "alsa-lib", "openjdk-17", "openjdk-21", "openjdk-25", "bash", "coreutils", "dash", "termux-tools"));
                while (!queue.isEmpty() && libPkgs.size() < 20) {
                    String name = queue.poll();
                    if (skip.contains(name) || libPkgs.contains(name) || !pkgs.containsKey(name)) continue;
                    libPkgs.add(name);
                    for (String d : pkgs.get(name).depends.split(",")) {
                        String dep = d.split("\\|")[0].trim().split("[ (]")[0].trim();
                        if (!dep.isEmpty()) queue.add(dep);
                    }
                }
                l.log("[installer] ライブラリ: " + String.join(", ", libPkgs));

                // 1) 全部ダウンロードして、1つずつハッシュを照合する（まだ展開しない）
                File jdkDeb = new File(dlDir, "jdk.deb");
                l.status("Java をダウンロード中…(約110MB・初回のみ)");
                fetchDeb(mirror, jdk, jdkDeb, true);
                List<File> libDebs = new ArrayList<>();
                l.status("ライブラリをダウンロード中…");
                for (String name : libPkgs) {
                    File d = new File(dlDir, name + ".deb");
                    fetchDeb(mirror, pkgs.get(name), d, false);
                    libDebs.add(d);
                }
                File caDeb = null;
                if (pkgs.containsKey("ca-certificates-java")) {
                    caDeb = new File(dlDir, "cacerts.deb");
                    fetchDeb(mirror, pkgs.get("ca-certificates-java"), caDeb, false);
                }
                l.log("[installer] ✓ ダウンロードした " + (libDebs.size() + (caDeb != null ? 2 : 1)) + " 個の .deb はすべてハッシュが一致しました");

                // 2) 照合が全部通ったので展開する
                l.status("Java を展開中…(1〜3分)");
                l.progress(-1, -1);
                // OpenJDK（動かすのに必要な部分だけ）
                Deb.extractData(jdkDeb, root, n -> {
                    n = strip(n);
                    if (!n.startsWith(jdkDir)) return null;
                    String r = n.substring(jdkDir.length());
                    if (r.startsWith("jmods") || r.startsWith("include") || r.startsWith("demo") || r.startsWith("man")
                            || r.equals("lib/ct.sym") || r.equals("lib/src.zip") || r.equals("lib/security/cacerts")) return null;
                    return r;
                });
                // Java が使うライブラリ（.so ファイル）
                for (File d : libDebs) {
                    Deb.extractData(d, root, n -> {
                        n = strip(n);
                        if (!n.startsWith(TPREFIX + "lib/lib") || !n.contains(".so")) return null;
                        String rest = n.substring((TPREFIX + "lib/").length());
                        if (rest.contains("/")) return null;
                        return "lib/" + rest;
                    });
                }
                // 証明書（HTTPS 通信に必要。Paper が初回起動時に公式の jar を取りに行くときなどに使う）
                if (caDeb != null)
                    Deb.extractData(caDeb, root, n -> strip(n).endsWith("certs/java/cacerts") ? "lib/security/cacerts" : null);
                deleteRec(dlDir);
                return mirror + "/" + jdk.filename;
            } catch (Exception e) {
                last = e;
                l.log("[installer] " + mirror + ": " + e.getMessage());
                if (e instanceof Net.ChecksumMismatch) l.log("[installer] このミラーは使わず、次のミラーで取り直します");
            }
        }
        deleteRec(root);
        deleteRec(dlDir);
        throw new IOException("Java をダウンロードできませんでした: " + (last != null ? last.getMessage() : ""));
    }

    /** 1つの .deb をダウンロードし、索引の SHA256 とサイズで照合する。照合できないものは使わない。 */
    private void fetchDeb(String mirror, Pkg pk, File dest, boolean showProgress) throws IOException {
        if (pk.sha256 == null || pk.sha256.isEmpty())
            throw new Net.ChecksumMismatch("索引に " + pk.name + " のハッシュがないため使えません");
        Net.download(mirror + "/" + pk.filename, dest, showProgress ? l::progress : null,
                Net.Checksum.sha256(pk.sha256, pk.size));
    }

    private static String strip(String n) {
        while (n.startsWith("./") || n.startsWith("/")) n = n.startsWith("./") ? n.substring(2) : n.substring(1);
        return n;
    }

    static File findJava(File root) {
        File direct = new File(root, "bin/java");
        if (direct.isFile()) return direct;
        File[] subs = root.listFiles();
        if (subs != null) for (File sd : subs) {
            File j = new File(sd, "bin/java");
            if (sd.isDirectory() && j.isFile()) return j;
        }
        return null;
    }

    static File findJli(File home) {
        for (String c : new String[]{"lib/libjli.so", "lib/jli/libjli.so", "lib/aarch64/jli/libjli.so"}) {
            File f = new File(home, c); if (f.isFile()) return f;
        }
        return null;
    }

    /** Returns null if the JRE looks runnable on this Android device, else a reason. */
    static String validJre(File java) {
        File home = java.getParentFile().getParentFile();
        File jli = findJli(home);
        ElfInfo e = ElfInfo.read(jli != null ? jli : java);
        if (!e.isElf) {
            if (e.head.contains("__PAGEZERO") || e.head.contains("__TEXT")) return "iPhone/Mac用(Mach-O)のJavaでした";
            if (e.head.startsWith("MZ")) return "Windows用のJavaでした";
            return e.toString();
        }
        if (!e.supportedHere()) return e.arch + "用のJavaでした (端末は " + Build.SUPPORTED_ABIS[0] + ")";
        if (jli == null) return "libjli.so がありません";
        return null;
    }

    /** サーバー本体の取得先と、照合用のハッシュ */
    private static final class Source {
        final String url; final Net.Checksum sum;
        Source(String url, Net.Checksum sum) { this.url = url; this.sum = sum; }
    }

    /** server.jar を（必要なら）ダウンロードして返す。 */
    File ensureServerJar(String type, String version) throws Exception {
        File dir = serverDir(ctx);
        String tag = type + "-" + (version == null || version.isEmpty() ? "latest" : version);
        File jar = new File(dir, "server.jar");
        File marker = new File(dir, ".jar-tag");
        if (jar.isFile() && marker.isFile() && read(marker).trim().equals(tag)) return jar;

        l.status("サーバー本体を検索中…");
        Source src;
        if ("paper".equals(type)) {
            try { src = paperSource(version); }
            catch (Exception e) { l.log("[installer] Paper取得失敗、Vanillaに切替: " + e.getMessage()); src = vanillaSource(version); }
        } else {
            src = vanillaSource(version);
        }
        l.log("[installer] server: " + src.url);
        l.status("サーバー本体をダウンロード中…");
        // 照合に失敗しても、今ある server.jar はそのまま残る（Net.download は照合が通ってから置き換える）
        Net.download(src.url, jar, l::progress, src.sum);
        l.log("[installer] ✓ サーバー本体のハッシュが一致しました (" + src.sum.algo + ")");
        write(marker, tag); // 完了の目印は照合が通った後にだけ書く
        return jar;
    }

    private Source paperSource(String version) throws Exception {
        // PaperMC Fill API (v3)。downloads に sha256 とサイズが載っている
        try {
            String base = "https://fill.papermc.io/v3/projects/paper";
            JSONArray candidates = new JSONArray();
            if (version != null && !version.isEmpty()) candidates.put(version);
            else {
                JSONObject vers = Net.getJson(base).getJSONObject("versions");
                Iterator<String> it = vers.keys();
                while (it.hasNext()) {
                    JSONArray arr = vers.getJSONArray(it.next());
                    for (int i = 0; i < arr.length(); i++) candidates.put(arr.getString(i));
                }
            }
            for (int i = 0; i < candidates.length() && i < 15; i++) {
                String v = candidates.getString(i);
                if (v.contains("-pre") || v.contains("-rc") || v.contains("snapshot")) continue;
                try {
                    JSONObject b = Net.getJson(base + "/versions/" + v + "/builds/latest");
                    if (!"STABLE".equalsIgnoreCase(b.optString("channel", "STABLE")) && (version == null || version.isEmpty())) continue;
                    JSONObject d = b.getJSONObject("downloads");
                    JSONObject def = d.has("server:default") ? d.getJSONObject("server:default") : d.getJSONObject(d.keys().next());
                    String sha = def.getJSONObject("checksums").getString("sha256");
                    l.log("[installer] Paper " + v + " build " + b.opt("id"));
                    return new Source(def.getString("url"), Net.Checksum.sha256(sha, def.optLong("size", -1)));
                } catch (Exception ignored) { }
            }
        } catch (Exception e) { l.log("[installer] Fill v3: " + e.getMessage()); }

        // 旧 v2 API（予備）。application に sha256 が載っている
        String base = "https://api.papermc.io/v2/projects/paper";
        String v = version;
        if (v == null || v.isEmpty()) {
            JSONArray vs = Net.getJson(base).getJSONArray("versions");
            v = vs.getString(vs.length() - 1);
        }
        JSONArray builds = Net.getJson(base + "/versions/" + v + "/builds").getJSONArray("builds");
        JSONObject b = builds.getJSONObject(builds.length() - 1);
        int num = b.getInt("build");
        JSONObject app = b.getJSONObject("downloads").getJSONObject("application");
        return new Source(base + "/versions/" + v + "/builds/" + num + "/downloads/" + app.getString("name"),
                Net.Checksum.sha256(app.getString("sha256"), -1));
    }

    private Source vanillaSource(String version) throws Exception {
        JSONObject man = Net.getJson("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        String v = version == null || version.isEmpty() ? man.getJSONObject("latest").getString("release") : version;
        JSONArray list = man.getJSONArray("versions");
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.getJSONObject(i);
            if (o.getString("id").equals(v)) {
                // バージョンごとの設定ファイル（メタ）も、一覧に載っている sha1 と照合してから読む
                String metaSha1 = o.optString("sha1", "");
                byte[] metaBytes = metaSha1.isEmpty() ? Net.getBytes(o.getString("url"))
                        : Net.getBytesVerified(o.getString("url"), Net.Checksum.sha1(metaSha1, -1));
                JSONObject server = new JSONObject(new String(metaBytes, "UTF-8"))
                        .getJSONObject("downloads").getJSONObject("server");
                l.log("[installer] Vanilla " + v);
                return new Source(server.getString("url"),
                        Net.Checksum.sha1(server.getString("sha1"), server.optLong("size", -1)));
            }
        }
        throw new IOException("バージョン " + v + " が見つかりません");
    }

    static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n); return bo.toString("UTF-8");
        }
    }
    static void write(File f, String s) throws IOException {
        try (OutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); }
    }
    static void deleteRec(File f) {
        File[] c = f.listFiles();
        if (c != null) for (File x : c) deleteRec(x);
        f.delete();
    }
}
