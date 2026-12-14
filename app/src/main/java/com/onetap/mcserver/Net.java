package com.onetap.mcserver;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

final class Net {
    static final String UA = "MCOneTap/1.0 (Android Minecraft server launcher)";

    interface Progress { void onProgress(long done, long total); }

    /**
     * ダウンロードしたファイルが「本物」かを確かめるための目印。
     * algo は "SHA-256" か "SHA-1"、hex はその値（16進数の文字列）、size は分かればバイト数（分からなければ -1）。
     * 配布元が公開しているハッシュ（ファイルの指紋のようなもの）と、手元で計算した値を比べる。
     */
    static final class Checksum {
        final String algo, hex; final long size;
        Checksum(String algo, String hex, long size) {
            if (hex == null || hex.trim().isEmpty()) throw new IllegalArgumentException("ハッシュが空です");
            this.algo = algo; this.hex = hex.trim().toLowerCase(Locale.ROOT); this.size = size;
        }
        static Checksum sha256(String hex, long size) { return new Checksum("SHA-256", hex, size); }
        static Checksum sha1(String hex, long size) { return new Checksum("SHA-1", hex, size); }
        @Override public String toString() { return algo + ":" + hex + (size >= 0 ? " (" + size + " bytes)" : ""); }
    }

    /** ハッシュやサイズが合わなかったときのエラー。このファイルは使わずに捨てる。 */
    static final class ChecksumMismatch extends IOException {
        ChecksumMismatch(String msg) { super(msg); }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", UA);
        int code = c.getResponseCode();
        // HttpURLConnection は http と https をまたぐ転送（リダイレクト）を自動ではたどらないので、自分でたどる
        for (int i = 0; i < 5 && code >= 300 && code < 400; i++) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            c = (HttpURLConnection) new URL(new URL(url), loc).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", UA);
            code = c.getResponseCode();
        }
        if (code != 200) { c.disconnect(); throw new IOException("HTTP " + code + ": " + url); }
        return c;
    }

    static byte[] getBytes(String url) throws IOException {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        } finally { c.disconnect(); }
    }

    static String getText(String url) throws IOException { return new String(getBytes(url), StandardCharsets.UTF_8); }

    static JSONObject getJson(String url) throws Exception { return new JSONObject(getText(url)); }
    static JSONArray getJsonArray(String url) throws Exception { return new JSONArray(getText(url)); }

    /** 小さなデータ（設定ファイルなど）を取ってきて、ハッシュが合ったときだけ中身を返す。 */
    static byte[] getBytesVerified(String url, Checksum expect) throws IOException {
        byte[] data = getBytes(url);
        check(url, expect, data.length, hex(digest(expect.algo).digest(data)));
        return data;
    }

    /**
     * ファイルをダウンロードし、ハッシュを照合してから dest に置く。
     * まず「dest.part」に書き込み、照合が通ったときだけ dest に置き換える。
     * 合わなければ .part を消してエラーにする（今ある dest は壊さない）。
     */
    static void download(String url, File dest, Progress p, Checksum expect) throws IOException {
        if (expect == null) throw new IOException("照合用のハッシュがないためダウンロードしません: " + url);
        File tmp = new File(dest.getPath() + ".part");
        MessageDigest md = digest(expect.algo);
        long done = fetch(url, tmp, p, md);
        try {
            check(url, expect, done, hex(md.digest()));
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        place(tmp, dest);
    }

    /**
     * ハッシュ照合なしのダウンロード。照合相手のハッシュが存在しないもの
     * （ユーザーが詳細設定で自分で指定したURL）にだけ使う。
     */
    static void downloadUnverified(String url, File dest, Progress p) throws IOException {
        File tmp = new File(dest.getPath() + ".part");
        fetch(url, tmp, p, null);
        place(tmp, dest);
    }

    private static long fetch(String url, File tmp, Progress p, MessageDigest md) throws IOException {
        HttpURLConnection c = open(url);
        long total = c.getContentLengthLong();
        long done = 0;
        try (InputStream in = new BufferedInputStream(c.getInputStream());
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] b = new byte[65536]; int n; long last = 0;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
                if (md != null) md.update(b, 0, n); // 書きながらハッシュも計算する
                done += n;
                if (p != null && done - last > 256 * 1024) { p.onProgress(done, total); last = done; }
            }
            if (p != null) p.onProgress(done, total);
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally { c.disconnect(); }
        return done;
    }

    private static void check(String url, Checksum expect, long size, String actualHex) throws ChecksumMismatch {
        if (expect.size >= 0 && expect.size != size)
            throw new ChecksumMismatch("サイズが一致しません（改ざんや破損の可能性）: " + name(url)
                    + " 期待 " + expect.size + " / 実際 " + size);
        if (!expect.hex.equals(actualHex))
            throw new ChecksumMismatch("ハッシュが一致しません（改ざんや破損の可能性）: " + name(url)
                    + " 期待 " + expect.hex + " / 実際 " + actualHex);
    }

    /** 照合済みの .part を本番の場所へ。rename は置き換えを一度に行うので、途中で壊れた状態にならない。 */
    private static void place(File tmp, File dest) throws IOException {
        if (tmp.renameTo(dest)) return;
        // 一部のストレージでは上書きの rename ができないので、そのときだけ消してから置く
        dest.delete();
        if (!tmp.renameTo(dest)) { tmp.delete(); throw new IOException("ファイルを置けませんでした: " + dest); }
    }

    static MessageDigest digest(String algo) throws IOException {
        try { return MessageDigest.getInstance(algo); }
        catch (Exception e) { throw new IOException("ハッシュ計算ができません: " + algo); }
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return sb.toString();
    }

    private static String name(String url) {
        int q = url.indexOf('?');
        String u = q >= 0 ? url.substring(0, q) : url;
        return u.substring(u.lastIndexOf('/') + 1);
    }
}
