package cn.slatt.littleskin;

import com.destroystokyo.paper.profile.ProfileProperty;
import net.skinsrestorer.api.PropertyUtils;
import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.property.InputDataResult;
import net.skinsrestorer.api.property.SkinIdentifier;
import net.skinsrestorer.api.property.SkinProperty;
import net.skinsrestorer.api.property.SkinType;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 离线服的皮肤兜底（配合 SkinsRestorer）：
 * 玩家没用 /skin 设置过皮肤时，进服后插件自己直连 Mojang 官方接口判断是不是正版：
 *  - 正版：从 Mojang 取正版皮肤，和当前皮肤不同就换上（纠正 SkinsRestorer 因查询超时套上的默认皮肤）；
 *  - 不是正版：按同名去 LittleSkin 查皮肤，经 MineSkin 签名后换上。
 * Mojang 从这台服务器访问时好时坏，所以查到过的皮肤都存盘：进服先换上存着的，再在后台更新；查不到就一直重试到玩家离开。
 * 不写进玩家的皮肤设置，玩家随时可以用 /skin 改成别的。
 * 玩家用 /skin 设置过的，进服后换上他设的那个：子服关掉了 SkinsRestorer 的进服换肤（会拖慢登录），得由这里补上。
 */
public final class LittleSkinPlugin extends JavaPlugin implements Listener {
    private static final long FRESH_MS = 10 * 60 * 1000L, DAY_MS = 24 * 60 * 60 * 1000L;

    private final SkinLookup lookup = new SkinLookup();
    private final ScheduledExecutorService pool = Executors.newScheduledThreadPool(4, r -> new Thread(r, "JinkraLittleSkin"));
    /** 正在查询或等着重试的玩家，同一个人不重复查 */
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final Object mineskin = new Object(); // MineSkin 免费接口有频率限制，一次只生成一个
    private SkinStore store;

    @Override
    public void onEnable() {
        try {
            Path file = getDataFolder().toPath().resolve("skins.json"), old = getDataFolder().toPath().resolveSibling("SlattLittleSkin").resolve("skins.json");
            if (!Files.exists(file) && Files.exists(old)) { // 插件原名 SlattLittleSkin，接着用那时存下的皮肤
                Files.createDirectories(file.getParent());
                Files.copy(old, file);
            }
            store = new SkinStore(file);
        } catch (Exception ex) {
            throw new IllegalStateException("读不了 skins.json，请删掉它再启动", ex);
        }
        getLogger().info("已存有 " + store.size() + " 个玩家的皮肤");
        getServer().getPluginManager().registerEvents(this, this);
        // 开服一分钟后，趁没人提前把来过的和白名单里的玩家的皮肤查好，每人隔几秒，免得被限流
        Set<String> names = new LinkedHashSet<>();
        for (OfflinePlayer p : Bukkit.getWhitelistedPlayers()) if (p.getName() != null) names.add(p.getName());
        for (OfflinePlayer p : Bukkit.getOfflinePlayers()) if (p.getName() != null) names.add(p.getName());
        long delay = 60;
        for (String n : names) {
            if (!n.matches("\\w{3,16}")) continue; // 基岩版玩家的名字带点号，不查
            SkinStore.Saved s = store.get(n);
            if (s != null && System.currentTimeMillis() - s.at() < DAY_MS) continue;
            pool.schedule(() -> warm(n, 0), delay, TimeUnit.SECONDS);
            delay += 4;
        }
    }

    @Override
    public void onDisable() {
        pool.shutdownNow();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        begin(e.getPlayer(), 1);
        // SkinsRestorer 查询超时的话，会过几秒才套上默认皮肤，再纠正一次
        begin(e.getPlayer(), 8);
        begin(e.getPlayer(), 25);
    }

    /** /skin clear、/skin update 之后 SkinsRestorer 也可能查不到，同样补上 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        String[] a = e.getMessage().substring(1).trim().split("\\s+");
        if (a.length < 2 || !a[0].equalsIgnoreCase("skin") || !(a[1].equalsIgnoreCase("clear") || a[1].equalsIgnoreCase("update"))) return;
        Player p = a.length > 2 ? Bukkit.getPlayerExact(a[2]) : e.getPlayer();
        if (p != null) for (int s : new int[]{2, 10, 25}) begin(p, s);
    }

    private void begin(Player p, int seconds) {
        UUID id = p.getUniqueId();
        String name = p.getName();
        pool.schedule(() -> {
            if (!waiting(id)) { applyOwn(id, name); return; }
            SkinStore.Saved s = store.get(name);
            if (s != null) apply(id, name, s);
            if ((s == null || System.currentTimeMillis() - s.at() > FRESH_MS) && busy.add(name)) refresh(id, name, 0);
        }, seconds, TimeUnit.SECONDS);
    }

    /** 还在线，而且没有自己设置过皮肤。用 /skin set 设成自己正版账号的也算没设过：SkinsRestorer 会一直用当时那份，之后换了披风不更新 */
    private boolean waiting(UUID id) {
        Player p = Bukkit.getPlayer(id);
        if (p == null) return false;
        SkinIdentifier set = SkinsRestorerProvider.get().getPlayerStorage().getSkinIdOfPlayer(id).orElse(null);
        if (set == null) return true;
        SkinStore.Saved s = store.get(p.getName());
        return set.getSkinType() == SkinType.PLAYER && s != null && s.premium()
                && set.getIdentifier().replace("-", "").equalsIgnoreCase(PropertyUtils.getSkinProfileData(SkinProperty.of(s.value(), s.signature())).getProfileId().replace("-", ""));
    }

    private void refresh(UUID id, String name, int attempt) {
        boolean again = false;
        try {
            if (!waiting(id)) return;
            SkinStore.Saved s = fetch(name);
            if (s != null) apply(id, name, s);
        } catch (Exception ex) {
            again = true;
            if (attempt == 0) getLogger().info("暂时查不到 " + name + " 的皮肤（" + reason(ex) + "），" + (store.get(name) != null ? "先用上次存的，" : "") + "会继续重试");
            pool.schedule(() -> refresh(id, name, attempt + 1), Math.min(120, 5L << Math.min(attempt, 5)), TimeUnit.SECONDS);
        } finally {
            if (!again) busy.remove(name);
        }
    }

    private void warm(String name, int attempt) {
        if (Bukkit.getPlayerExact(name) != null) return; // 已经进服的走上面的流程
        try {
            fetch(name);
        } catch (Exception ex) {
            if (attempt < 8) pool.schedule(() -> warm(name, attempt + 1), 60L * (attempt + 1), TimeUnit.SECONDS);
            else getLogger().info("提前查 " + name + " 的皮肤一直失败：" + reason(ex));
        }
    }

    private static String reason(Exception ex) { return ex instanceof SkinLookup.Unknown ? ex.getMessage() : ex.toString(); }

    /** 联网查并存盘。返回 null 表示确定没有皮肤，暂时查不到就抛异常 */
    private SkinStore.Saved fetch(String name) throws Exception {
        UUID premium = lookup.premiumUuid(name);
        SkinProperty prop = null;
        if (premium != null) {
            prop = lookup.mojangSkin(premium).orElse(null);
        } else {
            Optional<SkinLookup.Texture> tex = lookup.littleSkin(name);
            if (tex.isPresent()) synchronized (mineskin) {
                prop = SkinsRestorerProvider.get().getSkinStorage().findOrCreateSkinData(tex.get().url(), tex.get().variant()).map(InputDataResult::getProperty).orElse(null);
            }
        }
        SkinStore.Saved s = prop == null || hash(prop.getValue()) == null ? null
                : new SkinStore.Saved(premium != null, prop.getValue(), prop.getSignature(), System.currentTimeMillis());
        store.put(name, s);
        return s;
    }

    /** 换上玩家用 /skin 设的皮肤，只读已存下的数据，不联网 */
    private void applyOwn(UUID id, String name) {
        SkinsRestorerProvider.get().getPlayerStorage().getSkinOfPlayer(id).ifPresent(s -> apply(id, name, s, "自己设置的", false));
    }

    private void apply(UUID id, String name, SkinStore.Saved skin) {
        apply(id, name, SkinProperty.of(skin.value(), skin.signature()), skin.premium() ? "正版" : " LittleSkin ", !skin.premium());
    }

    /** 当前皮肤和目标不同时才换，避免无谓地刷新 */
    private void apply(UUID id, String name, SkinProperty skin, String kind, boolean tell) {
        Bukkit.getScheduler().runTask(this, () -> {
            Player p = Bukkit.getPlayer(id);
            if (p == null) return;
            String want = hash(skin.getValue());
            for (ProfileProperty pp : p.getPlayerProfile().getProperties()) {
                if ("textures".equals(pp.getName()) && want != null && want.equals(hash(pp.getValue()))) return;
            }
            SkinsRestorerProvider.get().getSkinApplier(Player.class).applySkin(p, skin);
            if (tell) p.sendRichMessage("<green>已从 LittleSkin 加载你的皮肤</green>");
            getLogger().info("已为 " + name + " 换上" + kind + "皮肤");
        });
    }

    /** 皮肤和披风的地址，任何一个变了都算换过 */
    private static String hash(String value) {
        try {
            var t = PropertyUtils.getSkinProfileData(value).getTextures();
            return t.getSKIN().getUrl() + (t.getCAPE() == null ? "" : t.getCAPE().getUrl());
        } catch (Throwable t) { return null; }
    }
}
