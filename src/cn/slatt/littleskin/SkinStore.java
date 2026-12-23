package cn.slatt.littleskin;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 查到过的皮肤存在 skins.json 里，Mojang 连不上时照样能用 */
final class SkinStore {
    /** premium：true 是正版皮肤，false 是 LittleSkin；at 是查到的时间 */
    record Saved(boolean premium, String value, String signature, long at) {}

    private final Path file;
    private final Map<String, Saved> skins = new ConcurrentHashMap<>();

    SkinStore(Path file) throws IOException {
        this.file = file;
        Files.createDirectories(file.getParent());
        if (Files.exists(file)) {
            Map<String, Saved> m = new Gson().fromJson(Files.readString(file), new TypeToken<Map<String, Saved>>() {}.getType());
            if (m != null) m.forEach((k, v) -> { if (v != null && v.value() != null && v.signature() != null) skins.put(k, v); });
        }
    }

    Saved get(String name) { return skins.get(name.toLowerCase()); }

    int size() { return skins.size(); }

    /** skin 为 null 表示确定没有皮肤 */
    synchronized void put(String name, Saved skin) throws IOException {
        if (skin == null) { if (skins.remove(name.toLowerCase()) == null) return; }
        else skins.put(name.toLowerCase(), skin);
        Path tmp = file.resolveSibling("skins.json.tmp");
        Files.writeString(tmp, new Gson().toJson(skins));
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
