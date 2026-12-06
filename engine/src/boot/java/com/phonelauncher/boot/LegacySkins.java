package com.phonelauncher.boot;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * Answers the skin, cape and sound list links Minecraft before 1.7.6 asks for over plain http. Mojang shut those links down, so
 * without this every player is Steve. A Microsoft account's players are looked up on Mojang's profile API; an offline
 * player gets the skin the launcher keeps for it and nothing goes out to the network. Skins are redrawn in the 64x32
 * layout old versions read.
 *
 * <p>The launcher turns it on with {@code -Dpl.legacySkins=online|offline}, plus {@code pl.legacySkins.player}, and
 * {@code .uuid} (online) or {@code .file} and {@code .slim} (offline).
 */
final class LegacySkins extends URLStreamHandler implements URLStreamHandlerFactory {
    /** Every host this class connects to; a launcher test checks each one is on the network guard's list or PLAYER_PROFILES. */
    static final String[] HOSTS = {"api.minecraftservices.com", "sessionserver.mojang.com", "textures.minecraft.net"};

    static final int SKIN = 0;
    static final int CAPE = 1;
    /**
     * Versions before 1.6 list their sounds from the MinecraftResources bucket, which no longer exists and whose name
     * anyone could take. A local 404 makes them load the sounds the launcher copied into resources/ instead.
     */
    static final int RESOURCES = 2;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern UUID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-fA-F]{32})\"");
    private static final Pattern VALUE = Pattern.compile("\"value\"\\s*:\\s*\"([A-Za-z0-9+/=]+)\"");
    private static final Pattern URL_FIELD = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SLIM = Pattern.compile("\"model\"\\s*:\\s*\"slim\"");
    private static final int MAX_BYTES = 1 << 20;

    private final URLStreamHandler http;
    private final boolean online;
    private final String player;
    private final String playerUuid;
    private final File playerFile;
    private final boolean playerSlim;
    private final Map<String, byte[]> answers = new HashMap<>();

    LegacySkins(URLStreamHandler http, boolean online, String player, String playerUuid, File playerFile, boolean playerSlim) {
        this.http = http;
        this.online = online;
        this.player = player;
        this.playerUuid = playerUuid;
        this.playerFile = playerFile;
        this.playerSlim = playerSlim;
    }

    static void install() {
        String mode = System.getProperty("pl.legacySkins");
        if (mode == null) return;
        try {
            String file = System.getProperty("pl.legacySkins.file");
            URL.setURLStreamHandlerFactory(new LegacySkins(
                stockHttpHandler(),
                "online".equals(mode),
                System.getProperty("pl.legacySkins.player", ""),
                System.getProperty("pl.legacySkins.uuid"),
                file == null ? null : new File(file),
                Boolean.getBoolean("pl.legacySkins.slim")));
            log("skin fix on (" + mode + ")");
        } catch (Throwable e) {
            log("skin fix off: " + e);
        }
    }

    /** The JVM's own http handler, read off a URL made before ours replaces it. */
    private static URLStreamHandler stockHttpHandler() throws ReflectiveOperationException, IOException {
        Field f = URL.class.getDeclaredField("handler");
        f.setAccessible(true);
        return (URLStreamHandler) f.get(new URL("http://localhost/"));
    }

    @Override
    protected int getDefaultPort() {
        return 80;
    }

    @Override
    public URLStreamHandler createURLStreamHandler(String protocol) {
        return "http".equals(protocol) ? this : null;
    }

    @Override
    protected URLConnection openConnection(URL u) throws IOException {
        return openConnection(u, null);
    }

    @Override
    protected URLConnection openConnection(URL u, Proxy proxy) throws IOException {
        Object[] ask = request(u);
        if (ask == null) {
            URL direct = new URL(null, u.toExternalForm(), http);
            return proxy == null ? direct.openConnection() : direct.openConnection(proxy);
        }
        int kind = (Integer) ask[0];
        return new Answer(u, kind == RESOURCES ? null : answer(kind, (String) ask[1]));
    }

    /** {kind, player name} for an old skin or cape link, or null for any other link. */
    static Object[] request(URL u) {
        String host = u.getHost().toLowerCase();
        String path = u.getPath();
        String name = null;
        int kind = SKIN;
        if (host.equals("s3.amazonaws.com") && path.startsWith("/MinecraftResources")) return new Object[] {RESOURCES, ""};
        if (host.equals("skins.minecraft.net") || host.equals("s3.amazonaws.com")) {
            if (path.startsWith("/MinecraftSkins/")) {
                name = path.substring("/MinecraftSkins/".length());
            } else if (path.startsWith("/MinecraftCloaks/")) {
                name = path.substring("/MinecraftCloaks/".length());
                kind = CAPE;
            }
        } else if (host.equals("www.minecraft.net") || host.equals("minecraft.net")) {
            if (path.startsWith("/skin/")) {
                name = path.substring("/skin/".length());
            } else if (path.equals("/cloak/get.jsp") && u.getQuery() != null && u.getQuery().startsWith("user=")) {
                name = u.getQuery().substring("user=".length());
                kind = CAPE;
            }
        }
        if (name == null) return null;
        if (name.endsWith(".png")) name = name.substring(0, name.length() - 4);
        return new Object[] {kind, name};
    }

    /**
     * The PNG to serve, or null for a 404, which old versions treat as "no skin". Only real answers are kept: after an
     * error or a timeout nothing is, so the next request asks again.
     */
    byte[] answer(int kind, String name) {
        String key = kind + ":" + name.toLowerCase();
        synchronized (answers) {
            if (answers.containsKey(key)) return answers.get(key);
        }
        byte[] png;
        try {
            png = NAME.matcher(name).matches() ? fetch(kind, name) : null;
        } catch (Exception e) {
            log("no " + (kind == SKIN ? "skin" : "cape") + " for " + name + " this time: " + e);
            return null;
        }
        synchronized (answers) {
            answers.put(key, png);
        }
        log((png == null ? "no " : "serving ") + (kind == SKIN ? "skin" : "cape") + " for " + name);
        return png;
    }

    private byte[] fetch(int kind, String name) throws IOException {
        boolean self = name.equalsIgnoreCase(player);
        if (!online) {
            return self && kind == SKIN && playerFile != null ? legacySkin(Files.readAllBytes(playerFile.toPath()), playerSlim) : null;
        }
        String uuid = self && playerUuid != null ? playerUuid : uuidOf(name);
        if (uuid == null) return null;
        String textures = texturesOf(uuid);
        if (textures == null) return null;
        String section = section(textures, kind == SKIN ? "SKIN" : "CAPE");
        if (section == null) return null;
        Matcher url = URL_FIELD.matcher(section);
        if (!url.find()) return null;
        byte[] png = get(textureUrl(url.group(1)));
        if (png == null) return null;
        return kind == SKIN ? legacySkin(png, SLIM.matcher(section).find()) : png;
    }

    private static String uuidOf(String name) throws IOException {
        byte[] body = get("https://api.minecraftservices.com/minecraft/profile/lookup/name/" + name);
        return body == null ? null : uuidFrom(new String(body, StandardCharsets.UTF_8));
    }

    private static String texturesOf(String uuid) throws IOException {
        byte[] body = get("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid);
        return body == null ? null : texturesFrom(new String(body, StandardCharsets.UTF_8));
    }

    static String uuidFrom(String lookup) {
        Matcher m = UUID.matcher(lookup);
        return m.find() ? m.group(1) : null;
    }

    /** The decoded "textures" property of a profile: {"textures":{"SKIN":{...},"CAPE":{...}}}. */
    static String texturesFrom(String profile) {
        Matcher m = VALUE.matcher(profile);
        return m.find() ? new String(Base64.getDecoder().decode(m.group(1)), StandardCharsets.UTF_8) : null;
    }

    /** The object that follows {@code "key":} in [json], braces included, or null. */
    static String section(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\\{").matcher(json);
        if (!m.find()) return null;
        int depth = 0;
        for (int i = m.end() - 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return json.substring(m.end() - 1, i + 1);
        }
        return null;
    }

    /** Profiles give http texture links; only textures.minecraft.net is fetched, and over https. */
    static String textureUrl(String link) throws IOException {
        URL u = new URL(new URL("https://textures.minecraft.net/"), link.replace("\\/", "/"));
        if (!u.getHost().equals("textures.minecraft.net")) throw new IOException("unexpected texture host " + u.getHost());
        return "https://textures.minecraft.net" + u.getPath();
    }

    /** GETs an https link on [HOSTS]; null when the server has nothing there, an IOException for any other failure. */
    private static byte[] get(String link) throws IOException {
        URL u = new URL(link);
        if (!"https".equals(u.getProtocol()) || !isAllowed(u.getHost())) throw new IOException("not an allowed link: " + link);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(10_000);
        c.setRequestProperty("User-Agent", "PhoneLauncher");
        try {
            int code = c.getResponseCode();
            if (isNothing(code)) return null;
            if (code != 200) throw new IOException("HTTP " + code + " from " + link);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) throw new IOException("response too large: " + link);
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    /** 404 for an unknown name or texture, 204 for an unknown UUID on the profile server. */
    static boolean isNothing(int code) {
        return code == 404 || code == 204;
    }

    static boolean isAllowed(String host) {
        for (String h : HOSTS) if (h.equals(host)) return true;
        return false;
    }

    /** [png] as a 64x32 skin: the second layer drawn onto the first, slim arms widened to 4 pixels. */
    static byte[] legacySkin(byte[] png, boolean slim) throws IOException {
        BufferedImage src = ImageIO.read(new ByteArrayInputStream(png));
        if (src == null) throw new IOException("not an image");
        int h = src.getHeight();
        if (src.getWidth() != 64 || (h != 64 && h != 32)) return png;
        int[] out = legacyPixels(src.getRGB(0, 0, 64, h, null, 0, 64), h, slim);
        BufferedImage img = new BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 64, 32, out, 0, 64);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bytes);
        return bytes.toByteArray();
    }

    /** ARGB rows of a 64-wide skin [height] tall, as the 64x32 rows old versions read. */
    static int[] legacyPixels(int[] argb, int height, boolean slim) {
        int[] out = new int[64 * 32];
        System.arraycopy(argb, 0, out, 0, out.length);
        if (height == 64) {
            // Rows 32-47 hold the leg, body and arm overlays; in the old layout they sit 16 rows up, over the base.
            for (int y = 32; y < 48; y++) {
                for (int x = 0; x < 56; x++) {
                    int i = (y - 16) * 64 + x;
                    out[i] = over(argb[y * 64 + x], out[i]);
                }
            }
        }
        if (slim) widenArm(out);
        return out;
    }

    /** Stretches the 3-pixel arm (x 40-53, rows 16-31) to the classic 4-pixel layout by repeating its last column. */
    private static void widenArm(int[] px) {
        int[] arm = new int[16 * 16];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                arm[y * 16 + x] = px[(16 + y) * 64 + 40 + x];
                px[(16 + y) * 64 + 40 + x] = 0;
            }
        }
        int[][] capFaces = {{4, 4, 5, 6, 6}, {8, 7, 8, 9, 9}};
        int[][] sideFaces = {{0, 0, 1, 2, 3}, {4, 4, 5, 6, 6}, {8, 7, 8, 9, 10}, {12, 11, 12, 13, 13}};
        for (int y = 0; y < 16; y++) {
            for (int[] face : y < 4 ? capFaces : sideFaces) {
                for (int i = 0; i < 4; i++) px[(16 + y) * 64 + 40 + face[0] + i] = arm[y * 16 + face[1 + i]];
            }
        }
    }

    private static int over(int src, int dst) {
        int sa = src >>> 24;
        if (sa == 255) return src;
        if (sa == 0) return dst;
        int da = dst >>> 24;
        int a = sa + da * (255 - sa) / 255;
        int rgb = 0;
        for (int shift = 0; shift < 24; shift += 8) {
            int s = src >> shift & 0xff;
            int d = dst >> shift & 0xff;
            rgb |= ((s * sa + d * da * (255 - sa) / 255) / a) << shift;
        }
        return a << 24 | rgb;
    }

    private static void log(String message) {
        System.out.println("[PhoneLauncher] " + message);
    }

    /** A finished reply: the PNG, or 404 when there is none. */
    static final class Answer extends HttpURLConnection {
        private final byte[] body;

        Answer(URL u, byte[] body) {
            super(u);
            this.body = body;
            responseCode = body == null ? 404 : 200;
            responseMessage = body == null ? "Not Found" : "OK";
        }

        @Override public void connect() { connected = true; }
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() { return responseCode; }
        @Override public int getContentLength() { return body == null ? -1 : body.length; }
        @Override public String getContentType() { return body == null ? null : "image/png"; }

        @Override
        public InputStream getInputStream() throws IOException {
            if (body == null) throw new FileNotFoundException(url.toString());
            return new ByteArrayInputStream(body);
        }
    }
}
