package cn.slatt.littleskin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.skinsrestorer.api.property.SkinProperty;
import net.skinsrestorer.api.property.SkinVariant;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 直连 Mojang 官方接口和 LittleSkin 的查询，名字对应的 UUID 缓存 10 分钟。连不上、被限流一律抛 Unknown，不当成“没有皮肤” */
final class SkinLookup {
    // 可以用 -Dslatt.skin.xxx 换成本地的假接口来测试
    private static final String API = System.getProperty("slatt.skin.api", "https://api.mojang.com");
    private static final String SERVICES = System.getProperty("slatt.skin.services", "https://api.minecraftservices.com");
    private static final String SESSION = System.getProperty("slatt.skin.session", "https://sessionserver.mojang.com");
    private static final String CSL = "https://littleskin.cn/csl/";
    private static final String TEXTURES = "https://littleskin.cn/textures/";
    private static final long CACHE_MS = 10 * 60 * 1000L;

    record Texture(String url, SkinVariant variant) {}
    /** uuid == null 表示确定不是正版 */
    private record Premium(UUID uuid, long at) {}
    private record Cached(Optional<Texture> texture, long at) {}
    static final class Unknown extends Exception { Unknown(String m) { super(m); } }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
    private final Map<String, Premium> premiums = new ConcurrentHashMap<>();
    private final Map<String, Cached> littleskin = new ConcurrentHashMap<>();

    private HttpResponse<String> get(String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6))
                .header("User-Agent", "JinkraLittleSkin/1.2").GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 正版返回 UUID，确定不是正版返回 null，两个接口都查不出来抛 Unknown */
    UUID premiumUuid(String name) throws Unknown {
        String key = name.toLowerCase();
        Premium c = premiums.get(key);
        if (c != null && System.currentTimeMillis() - c.at() < CACHE_MS) return c.uuid();
        String enc = URLEncoder.encode(name, StandardCharsets.UTF_8);
        String last = "";
        for (String url : new String[]{API + "/users/profiles/minecraft/" + enc,
                SERVICES + "/minecraft/profile/lookup/name/" + enc}) {
            try {
                HttpResponse<String> r = get(url);
                if (r.statusCode() == 200) {
                    String raw = JsonParser.parseString(r.body()).getAsJsonObject().get("id").getAsString();
                    UUID u = UUID.fromString(raw.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5"));
                    premiums.put(key, new Premium(u, System.currentTimeMillis()));
                    return u;
                }
                if (r.statusCode() == 204 || r.statusCode() == 404) {
                    premiums.put(key, new Premium(null, System.currentTimeMillis()));
                    return null;
                }
                last = "HTTP " + r.statusCode();
            } catch (Exception ex) {
                last = ex.toString();
            }
        }
        throw new Unknown(last);
    }

    /** 从 Mojang 会话服务器取带签名的正版皮肤，空表示这个账号没有皮肤 */
    Optional<SkinProperty> mojangSkin(UUID uuid) throws Exception {
        HttpResponse<String> r = get(SESSION + "/session/minecraft/profile/" + uuid.toString().replace("-", "") + "?unsigned=false");
        if (r.statusCode() == 204 || r.statusCode() == 404) return Optional.empty();
        if (r.statusCode() != 200) throw new Unknown("取皮肤 HTTP " + r.statusCode());
        JsonArray props = JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonArray("properties");
        if (props == null) return Optional.empty();
        for (JsonElement e : props) {
            JsonObject o = e.getAsJsonObject();
            if ("textures".equals(str(o, "name")) && str(o, "value") != null && str(o, "signature") != null)
                return Optional.of(SkinProperty.of(str(o, "value"), str(o, "signature")));
        }
        return Optional.empty();
    }

    /** 按名字查 LittleSkin 皮肤贴图 */
    Optional<Texture> littleSkin(String name) throws Exception {
        String key = name.toLowerCase();
        Cached c = littleskin.get(key);
        if (c != null && System.currentTimeMillis() - c.at() < CACHE_MS) return c.texture();
        HttpResponse<String> r = get(CSL + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20") + ".json");
        if (r.statusCode() != 200 && r.statusCode() != 404) throw new Unknown("LittleSkin HTTP " + r.statusCode());
        Optional<Texture> t = r.statusCode() == 200 ? parse(r.body()) : Optional.empty();
        littleskin.put(key, new Cached(t, System.currentTimeMillis()));
        return t;
    }

    /** CustomSkinLoader 格式：{"username":..,"skins":{"default"|"slim": hash}} */
    static Optional<Texture> parse(String body) {
        JsonElement root = JsonParser.parseString(body);
        if (!root.isJsonObject()) return Optional.empty();
        JsonObject o = root.getAsJsonObject();
        if (o.has("skins") && o.get("skins").isJsonObject()) {
            JsonObject s = o.getAsJsonObject("skins");
            String slim = str(s, "slim"), def = str(s, "default");
            if (slim != null && def == null) return Optional.of(new Texture(TEXTURES + slim, SkinVariant.SLIM));
            if (def != null) return Optional.of(new Texture(TEXTURES + def, SkinVariant.CLASSIC));
        }
        String skin = str(o, "skin");
        if (skin != null) return Optional.of(new Texture(TEXTURES + skin, SkinVariant.CLASSIC));
        return Optional.empty();
    }

    static String str(JsonObject o, String k) {
        JsonElement v = o.get(k);
        return v != null && v.isJsonPrimitive() && !v.getAsString().isBlank() ? v.getAsString() : null;
    }
}
