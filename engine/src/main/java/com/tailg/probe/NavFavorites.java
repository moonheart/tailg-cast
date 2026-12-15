package com.tailg.probe;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 高德摩托车导航的收藏点。
 *
 * <p>坐标默认按 GCJ-02（高德/腾讯地图地点详情里的坐标）存；如果用户填的是
 * GPS 原始 WGS-84，{@code dev=1} 让高德自己做国测加密偏移。</p>
 */
public final class NavFavorites {

    public static final class Favorite {
        public String id = "";
        public String name = "";
        public double lat = 0;
        public double lon = 0;
        /** 0 = GCJ-02（已加密）；1 = WGS-84（需要高德转换）。 */
        public int dev = 0;
        public String address = "";
        public long createdAt = 0;

        /** 高德摩托车路线规划 URI（内部类型 t=11）。 */
        public String motorUri() {
            return motorUri(MAP_AMAP);
        }

        /** 按指定地图应用生成骑行/摩托车路线规划 URI。 */
        public String motorUri(String provider) {
            String label = name == null ? "" : name.trim();
            if (label.length() == 0) label = "目的地";
            String encoded;
            try {
                encoded = URLEncoder.encode(label, "UTF-8").replace("+", "%20");
            } catch (Throwable t) {
                encoded = label;
            }
            if (MAP_BAIDU.equals(provider)) {
                return "baidumap://map/direction?destination="
                        + String.format(Locale.US, "latlng:%.6f,%.6f%%7Cname:", lat, lon) + encoded
                        + "&coord_type=" + (dev == 1 ? "wgs84" : "gcj02")
                        + "&mode=riding"
                        + "&riding_type=1"
                        + "&src=andr.tailg.cast";
            }
            return "amapuri://route/plan/?sourceApplication=tailg-cast"
                    + "&dlat=" + String.format(Locale.US, "%.6f", lat)
                    + "&dlon=" + String.format(Locale.US, "%.6f", lon)
                    + "&dname=" + encoded
                    + "&dev=" + (dev == 1 ? 1 : 0)
                    + "&t=11";
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("lat", lat);
            o.put("lon", lon);
            o.put("dev", dev);
            o.put("address", address);
            o.put("createdAt", createdAt);
            return o;
        }

        static Favorite fromJson(JSONObject o) {
            Favorite f = new Favorite();
            f.id = o.optString("id", "");
            f.name = o.optString("name", "");
            f.lat = o.optDouble("lat", 0);
            f.lon = o.optDouble("lon", 0);
            f.dev = o.optInt("dev", 0);
            f.address = o.optString("address", "");
            f.createdAt = o.optLong("createdAt", 0);
            return f;
        }
    }

    /** 按时间段自动选择目的地的规则，支持跨午夜（例如 18:00–06:00）。 */
    public static final class TimeRule {
        public String id = "";
        /** 开始时间（一天中的分钟数，0..1439）。 */
        public int startMinute = 0;
        /** 结束时间（一天中的分钟数，0..1439；不含边界，跨午夜时 startMinute > endMinute）。 */
        public int endMinute = 0;
        public String favoriteId = "";

        public boolean matches(int minuteOfDay) {
            int m = normalizeMinute(minuteOfDay);
            int s = normalizeMinute(startMinute);
            int e = normalizeMinute(endMinute);
            if (s == e) return true;
            if (s < e) return m >= s && m < e;
            return m >= s || m < e;
        }

        public String rangeLabel() {
            return formatMinute(startMinute) + "–" + formatMinute(endMinute);
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("startMinute", normalizeMinute(startMinute));
            o.put("endMinute", normalizeMinute(endMinute));
            o.put("favoriteId", favoriteId);
            return o;
        }

        static TimeRule fromJson(JSONObject o) {
            TimeRule r = new TimeRule();
            r.id = o.optString("id", "");
            r.startMinute = normalizeMinute(o.optInt("startMinute", 0));
            r.endMinute = normalizeMinute(o.optInt("endMinute", 0));
            r.favoriteId = o.optString("favoriteId", "");
            return r;
        }
    }

    public static int normalizeMinute(int minute) {
        int m = minute % 1440;
        return m < 0 ? m + 1440 : m;
    }

    public static String formatMinute(int minute) {
        int m = normalizeMinute(minute);
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    public static int currentMinuteOfDay() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }

    public static final String MAP_AMAP = "amap";
    public static final String MAP_BAIDU = "baidu";
    public static final String PKG_AMAP = "com.autonavi.minimap";
    public static final String PKG_BAIDU = "com.baidu.BaiduMap";
    public static final String ACT_AMAP = "com.autonavi.minimap/com.autonavi.map.activity.SplashActivity";
    public static final String ACT_BAIDU = "";

    private static final String PREFS = "tailg_nav";
    private static final String KEY_LIST = "favorites";
    private static final String KEY_ACTIVE = "activeId";
    private static final String KEY_AUTO = "autoStart";
    private static final String KEY_MAP_PROVIDER = "mapProvider";
    private static final String KEY_SCHEDULE_ENABLED = "scheduleEnabled";
    private static final String KEY_TIME_RULES = "timeRules";

    private NavFavorites() {
    }

    public static synchronized List<Favorite> list(Context ctx) {
        List<Favorite> out = new ArrayList<Favorite>();
        SharedPreferences sp = sp(ctx);
        String raw = sp.getString(KEY_LIST, "");
        if (raw == null || raw.length() == 0) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Favorite f = Favorite.fromJson(o);
                if (f.id.length() == 0) f.id = UUID.randomUUID().toString();
                if (f.name.length() == 0) f.name = "未命名";
                out.add(f);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static synchronized Favorite active(Context ctx) {
        return activeAt(ctx, currentMinuteOfDay());
    }

    public static synchronized Favorite activeAt(Context ctx, int minuteOfDay) {
        List<Favorite> all = list(ctx);
        if (all.isEmpty()) return null;
        if (isScheduleEnabled(ctx)) {
            TimeRule hit = matchedRuleAt(listRules(ctx), all, minuteOfDay);
            if (hit != null) {
                for (Favorite f : all) {
                    if (f.id.equals(hit.favoriteId)) return f;
                }
            }
        }
        String id = activeId(ctx);
        for (Favorite f : all) {
            if (f.id.equals(id)) return f;
        }
        return all.get(0);
    }

    public static synchronized TimeRule matchedRule(Context ctx) {
        if (!isScheduleEnabled(ctx)) return null;
        return matchedRuleAt(listRules(ctx), list(ctx), currentMinuteOfDay());
    }

    public static TimeRule matchedRuleAt(List<TimeRule> rules, List<Favorite> favorites, int minuteOfDay) {
        if (rules == null || favorites == null || rules.isEmpty() || favorites.isEmpty()) return null;
        for (TimeRule r : rules) {
            if (r == null || r.favoriteId == null || r.favoriteId.length() == 0) continue;
            if (!r.matches(minuteOfDay)) continue;
            for (Favorite f : favorites) {
                if (f != null && r.favoriteId.equals(f.id)) return r;
            }
        }
        return null;
    }

    public static synchronized boolean isScheduleEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_SCHEDULE_ENABLED, false);
    }

    public static synchronized void setScheduleEnabled(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_SCHEDULE_ENABLED, on).apply();
        if (on) {
            ensureDefaultRules(ctx);
        }
    }

    public static synchronized List<TimeRule> listRules(Context ctx) {
        List<TimeRule> out = new ArrayList<TimeRule>();
        String raw = sp(ctx).getString(KEY_TIME_RULES, "");
        if (raw == null || raw.length() == 0) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                TimeRule r = TimeRule.fromJson(o);
                if (r.id.length() == 0) r.id = UUID.randomUUID().toString();
                if (r.favoriteId.length() == 0) continue;
                out.add(r);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static synchronized void saveRule(Context ctx, TimeRule rule) {
        if (rule == null || rule.favoriteId == null || rule.favoriteId.length() == 0) return;
        if (rule.id == null || rule.id.length() == 0) {
            rule.id = UUID.randomUUID().toString();
        }
        rule.startMinute = normalizeMinute(rule.startMinute);
        rule.endMinute = normalizeMinute(rule.endMinute);
        List<TimeRule> all = listRules(ctx);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(rule.id)) {
                all.set(i, rule);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(rule);
        writeRules(ctx, all);
    }

    public static synchronized void deleteRule(Context ctx, String ruleId) {
        if (ruleId == null) return;
        List<TimeRule> all = listRules(ctx);
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(ruleId)) {
                all.remove(i);
                break;
            }
        }
        writeRules(ctx, all);
    }

    /** 首次开启按时段切换且尚未配置规则时，自动根据常用目的地生成早晚默认规则。 */
    public static synchronized List<TimeRule> ensureDefaultRules(Context ctx) {
        List<TimeRule> existing = listRules(ctx);
        if (!existing.isEmpty()) return existing;
        List<Favorite> all = list(ctx);
        List<TimeRule> defaults = buildDefaultRules(all);
        if (!defaults.isEmpty()) {
            writeRules(ctx, defaults);
        }
        return defaults;
    }

    public static List<TimeRule> buildDefaultRules(List<Favorite> favorites) {
        List<TimeRule> out = new ArrayList<TimeRule>();
        if (favorites == null || favorites.isEmpty()) return out;
        Favorite work = null;
        Favorite home = null;
        for (Favorite f : favorites) {
            String n = f.name == null ? "" : f.name;
            if (work == null && (n.contains("公司") || n.contains("单位") || n.contains("上班"))) {
                work = f;
            } else if (home == null && (n.contains("家") || n.contains("住"))) {
                home = f;
            }
        }
        if (work == null && home == null) {
            home = favorites.get(0);
            if (favorites.size() > 1) work = favorites.get(1);
        } else if (work == null && favorites.size() > 1) {
            for (Favorite f : favorites) {
                if (!f.id.equals(home.id)) {
                    work = f;
                    break;
                }
            }
        } else if (home == null && favorites.size() > 1) {
            for (Favorite f : favorites) {
                if (!f.id.equals(work.id)) {
                    home = f;
                    break;
                }
            }
        }
        if (work != null && home != null) {
            TimeRule morning = new TimeRule();
            morning.id = UUID.randomUUID().toString();
            morning.startMinute = 5 * 60;
            morning.endMinute = 13 * 60;
            morning.favoriteId = work.id;
            out.add(morning);

            TimeRule evening = new TimeRule();
            evening.id = UUID.randomUUID().toString();
            evening.startMinute = 13 * 60;
            evening.endMinute = 5 * 60;
            evening.favoriteId = home.id;
            out.add(evening);
        } else {
            Favorite only = work != null ? work : home;
            TimeRule full = new TimeRule();
            full.id = UUID.randomUUID().toString();
            full.startMinute = 0;
            full.endMinute = 0;
            full.favoriteId = only.id;
            out.add(full);
        }
        return out;
    }

    public static synchronized String activeId(Context ctx) {
        String id = sp(ctx).getString(KEY_ACTIVE, "");
        List<Favorite> all = list(ctx);
        if (id != null && id.length() > 0) {
            for (Favorite f : all) {
                if (f.id.equals(id)) return id;
            }
        }
        return all.isEmpty() ? "" : all.get(0).id;
    }

    public static synchronized void save(Context ctx, Favorite f) {
        if (f == null) return;
        if (f.id == null || f.id.length() == 0) {
            f.id = UUID.randomUUID().toString();
        }
        if (f.createdAt <= 0) f.createdAt = System.currentTimeMillis();
        List<Favorite> all = list(ctx);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(f.id)) {
                all.set(i, f);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(f);
        writeList(ctx, all);
        String active = sp(ctx).getString(KEY_ACTIVE, "");
        if (active == null || active.length() == 0) {
            sp(ctx).edit().putString(KEY_ACTIVE, f.id).apply();
        }
    }

    public static synchronized void delete(Context ctx, String id) {
        if (id == null) return;
        List<Favorite> all = list(ctx);
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(id)) {
                all.remove(i);
                break;
            }
        }
        writeList(ctx, all);
        if (id.equals(sp(ctx).getString(KEY_ACTIVE, ""))) {
            sp(ctx).edit().putString(KEY_ACTIVE, all.isEmpty() ? "" : all.get(0).id).apply();
        }
        List<TimeRule> rules = listRules(ctx);
        boolean rulesChanged = false;
        for (int i = rules.size() - 1; i >= 0; i--) {
            if (id.equals(rules.get(i).favoriteId)) {
                rules.remove(i);
                rulesChanged = true;
            }
        }
        if (rulesChanged) writeRules(ctx, rules);
    }

    public static synchronized void setActive(Context ctx, String id) {
        sp(ctx).edit().putString(KEY_ACTIVE, id == null ? "" : id).apply();
    }

    public static synchronized boolean isAutoStart(Context ctx) {
        return sp(ctx).getBoolean(KEY_AUTO, false);
    }

    public static synchronized void setAutoStart(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_AUTO, on).apply();
    }

    public static synchronized String getMapProvider(Context ctx) {
        String v = sp(ctx).getString(KEY_MAP_PROVIDER, MAP_AMAP);
        return MAP_BAIDU.equals(v) ? MAP_BAIDU : MAP_AMAP;
    }

    public static synchronized void setMapProvider(Context ctx, String provider) {
        String v = MAP_BAIDU.equals(provider) ? MAP_BAIDU : MAP_AMAP;
        sp(ctx).edit().putString(KEY_MAP_PROVIDER, v).apply();
    }

    public static String packageFor(String provider) {
        return MAP_BAIDU.equals(provider) ? PKG_BAIDU : PKG_AMAP;
    }

    public static String activityFor(String provider) {
        return MAP_BAIDU.equals(provider) ? ACT_BAIDU : ACT_AMAP;
    }

    public static String labelFor(String provider) {
        return MAP_BAIDU.equals(provider) ? "百度地图" : "高德地图";
    }

    public static String shortLabelFor(String provider) {
        return MAP_BAIDU.equals(provider) ? "百度" : "高德";
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void writeList(Context ctx, List<Favorite> all) {
        JSONArray arr = new JSONArray();
        for (Favorite f : all) {
            try {
                arr.put(f.toJson());
            } catch (Throwable ignored) {
            }
        }
        sp(ctx).edit().putString(KEY_LIST, arr.toString()).apply();
    }

    private static void writeRules(Context ctx, List<TimeRule> rules) {
        JSONArray arr = new JSONArray();
        for (TimeRule r : rules) {
            try {
                arr.put(r.toJson());
            } catch (Throwable ignored) {
            }
        }
        sp(ctx).edit().putString(KEY_TIME_RULES, arr.toString()).apply();
    }
}
