package com.digma.androvault;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AndroeedParser {
    private static final String BASE = "https://androeed.io";
    private static final String UA = "Mozilla/5.0 (Linux; Android 14; Tablet) AppleWebKit/537.36 Chrome/128.0 Mobile Safari/537.36";

    private AndroeedParser() {}

    public static String httpGet(String fullUrl, String referer) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.6");
        if (referer != null) conn.setRequestProperty("Referer", referer);
        int code = conn.getResponseCode();
        InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while (in != null && (n = in.read(buf)) != -1) out.write(buf, 0, n);
        conn.disconnect();
        if (code >= 400) throw new Exception("HTTP " + code + " при загрузке " + fullUrl);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    public static JSONObject fetchCatalog(String tab, String query, int page) throws Exception {
        return fetchCatalog(tab, query, "", 0, 0, page);
    }

    public static JSONObject fetchCatalog(String tab, String query, String sort, int categoryId, int modType, int page) throws Exception {
        StringBuilder ub = new StringBuilder(BASE);
        if ("search".equals(tab) && query != null && !query.trim().isEmpty()) {
            ub.append("/search?q=").append(URLEncoder.encode(query.trim(), "UTF-8")).append("&lang=ru");
        } else {
            if ("games".equals(tab)) ub.append("/games?lang=ru");
            else if ("apps".equals(tab)) ub.append("/apps?lang=ru");
            else if ("mods".equals(tab)) ub.append("/mods?lang=ru");
            else if ((sort != null && !sort.isEmpty()) || categoryId > 0 || modType > 0) ub.append("/games?lang=ru");
            else ub.append("/?lang=ru");

            if (sort != null && !sort.isEmpty()) {
                ub.append("&sort=").append(URLEncoder.encode(sort, "UTF-8"));
            }
            if (categoryId > 0) {
                ub.append("&category_id=").append(categoryId);
            }
            if (modType > 0) {
                ub.append("&mod_type=").append(modType);
            }
            if (page > 1) {
                ub.append("&page=").append(page);
            }
        }
        String url = ub.toString();

        String html = httpGet(url, BASE + "/?lang=ru");
        JSONObject res = new JSONObject();
        JSONArray featured = new JSONArray();
        JSONArray items = new JSONArray();
        Set<String> seenFeatured = new HashSet<>();
        Set<String> seenItems = new HashSet<>();

        // 1. Parse poster_item (hero / showcase banners on home page)
        Matcher pm = Pattern.compile("<a\\s+class=\"poster_item\"\\s+href=\"(/app/([^\"]+))\"[^>]*>(.*?)</a>\\s*(?=<a\\s+class=\"poster_item\"|</div>\\s*</div>)", Pattern.DOTALL).matcher(html);
        while (pm.find()) {
            String slug = pm.group(2);
            if (!seenFeatured.add(slug)) continue;
            String block = pm.group(3);
            String poster = absUrl(firstMatch(block, "<img[^>]+src=\"([^\"]+)\""));
            String title = cleanText(firstMatch(block, "<img[^>]+alt=\"([^\"]+)\""));
            if (title.isEmpty()) title = cleanText(firstMatch(block, "class=\"title\"[^>]*>(?:<div class=\"labels\">.*?</div>)?([^<]+)"));
            boolean isMod = block.contains("class=\"modder\"") || block.contains("mod_label") || block.contains("class=\"mod");
            String modLabel = cleanText(firstMatch(block, "class=\"mod_label\"[^>]*>(.*?)</span>"));
            String buildsCnt = firstMatch(block, "<span class=\"bei\">\\s*<b>(\\d+)</b>\\s*<span>Сбор");
            JSONObject obj = new JSONObject();
            obj.put("slug", slug);
            obj.put("title", title);
            obj.put("poster", poster);
            obj.put("icon", deriveIconFromPoster(poster));
            obj.put("isMod", isMod);
            obj.put("modLabel", modLabel);
            obj.put("buildsCount", buildsCnt.isEmpty() ? 1 : parseIntSafe(buildsCnt, 1));
            featured.put(obj);
        }

        // 2. Parse <div class="item..."> catalog tiles
        Matcher im = Pattern.compile("<div\\s+class=\"item([^\"]*)\"[^>]*>\\s*<a\\s+href=\"(/app/([^\"]+))\"[^>]*>(.*?)</a>\\s*</div>", Pattern.DOTALL).matcher(html);
        while (im.find()) {
            String cls = im.group(1);
            String slug = im.group(3);
            if (!seenItems.add(slug)) continue;
            String block = im.group(4);
            String icon = absUrl(firstMatch(block, "<div\\s+class=\"ico\"[^>]*>.*?<img[^>]+src=\"([^\"]+)\""));
            String altTitle = cleanText(firstMatch(block, "<img[^>]+alt=\"([^\"]+)\""));
            String title = cleanText(firstMatch(block, "<div\\s+class=\"title\"[^>]*>(.*?)</div>"));
            if (title.isEmpty()) title = altTitle;
            String desc = cleanText(firstMatch(block, "<div\\s+class=\"desc\"[^>]*>(.*?)</div>"));
            String size = cleanText(firstMatch(block, "<div\\s+class=\"sub_info\"[^>]*>.*?<b>(.*?)</b>"));
            String version = cleanText(firstMatch(block, "<div\\s+class=\"version\"[^>]*>(.*?)</div>"));
            String updated = cleanText(firstMatch(block, "<div\\s+class=\"updated\"[^>]*>(.*?)</div>"));
            String modLabel = cleanText(firstMatch(block, "<span\\s+class=\"mod_label\"[^>]*>(.*?)</span>"));
            String likes = firstMatch(block, "gap025\"[^>]*>.*?</svg>\\s*(\\d+)");
            boolean isMod = !modLabel.isEmpty() || block.contains("class=\"mod_");

            // Check if featured list had high-res poster for this slug
            String poster = "";
            for (int i = 0; i < featured.length(); i++) {
                JSONObject f = featured.getJSONObject(i);
                if (slug.equals(f.optString("slug"))) {
                    poster = f.optString("poster");
                    break;
                }
            }
            if (poster.isEmpty() && !icon.isEmpty()) {
                poster = derivePosterFromIcon(icon);
            }

            JSONObject obj = new JSONObject();
            obj.put("slug", slug);
            obj.put("title", title);
            obj.put("icon", icon);
            obj.put("poster", poster);
            obj.put("desc", desc);
            obj.put("size", size);
            obj.put("version", version);
            obj.put("updated", updated);
            obj.put("modLabel", modLabel);
            obj.put("likes", parseIntSafe(likes, 0));
            obj.put("isMod", isMod);
            items.put(obj);
        }

        res.put("tab", tab);
        res.put("query", query == null ? "" : query);
        res.put("featured", featured);
        res.put("items", items);
        return res;
    }

    public static JSONObject fetchAppDetail(String slug) throws Exception {
        String url = BASE + "/app/" + slug + "?lang=ru";
        String html = httpGet(url, BASE + "/?lang=ru");

        JSONObject detail = new JSONObject();
        detail.put("slug", slug);
        detail.put("url", url);

        String title = cleanText(firstMatch(html, "<h1[^>]*>(.*?)</h1>"));
        if (title.isEmpty()) title = cleanText(firstMatch(html, "<title>(.*?)\\s*[-—].*?</title>"));
        detail.put("title", title);

        String poster = absUrl(firstMatch(html, "<img[^>]+src=\"([^\"]*_poster[^\"]+)\""));
        String icon = absUrl(firstMatch(html, "<img[^>]+src=\"([^\"]*_ico[^\"]+)\""));
        detail.put("poster", poster);
        detail.put("icon", icon);

        // Russian summary from meta description (date, version, mod, size)
        String metaDesc = cleanText(firstMatch(html, "<meta[^>]+name=\"description\"[^>]+content=\"([^\"]+)\""));
        String ruSummary = "";
        int emDash = metaDesc.indexOf(" — ");
        if (emDash > 0) ruSummary = metaDesc.substring(0, emDash).trim();
        else if (!metaDesc.isEmpty()) ruSummary = metaDesc;
        detail.put("ruSummary", ruSummary);

        // Description: try software description block or JSON-LD
        String desc = cleanText(firstMatch(html, "<div[^>]+class=\"[^\"]*app_desc[^\"]*\"[^>]*>(.*?)</div>"));
        if (desc.isEmpty()) {
            Matcher jm = Pattern.compile("\"SoftwareApplication\".*?\"description\":\"([^\"]+)\"", Pattern.DOTALL).matcher(html);
            if (jm.find()) desc = unescapeJsonString(jm.group(1));
        }
        detail.put("description", desc);

        // Screenshots (high-res data-src first)
        JSONArray screenshots = new JSONArray();
        Set<String> seenScr = new HashSet<>();
        Matcher sm = Pattern.compile("(?:data-src|src)=\"([^\"]*/_u/screenshots/[^\"]+)\"").matcher(html);
        while (sm.find()) {
            String sUrl = absUrl(sm.group(1)).replace("-w300-", "-maxw1000-");
            if (seenScr.add(sUrl)) screenshots.put(sUrl);
            if (screenshots.length() >= 8) break;
        }
        detail.put("screenshots", screenshots);

        // Category from BreadcrumbList JSON-LD
        String category = "";
        Matcher bm = Pattern.compile("\"position\":3,\"name\":\"([^\"]+)\"").matcher(html);
        if (bm.find()) category = unescapeJsonString(bm.group(1));
        detail.put("category", category);

        // Builds: match from .build_body up to share/end of build_actions
        JSONArray builds = new JSONArray();
        Set<String> seenIds = new HashSet<>();
        Matcher dlM = Pattern.compile("<div\\s+class=\"build_body\"(.*?)<a\\s+class=\"button\\s+build_download\"\\s+href=\"/download\\?id=([A-Za-z0-9_-]+)\"(.*?)</div>\\s*</div>", Pattern.DOTALL).matcher(html);
        while (dlM.find()) {
            String dlId = dlM.group(2);
            if (!seenIds.add(dlId)) continue;
            String body = dlM.group(1);
            String tail = dlM.group(3);

            String bTitle = cleanText(firstMatch(body, "<h3\\s+class=\"build_title\"[^>]*>(.*?)</h3>"));
            String author = cleanText(firstMatch(body, "<a\\s+class=\"build_author\"[^>]*>(.*?)</a>"));
            String date = cleanText(firstMatch(body, "<span\\s+class=\"build_date\"[^>]*>(.*?)</span>"));
            String bDesc = cleanText(firstMatch(body, "data-build-desc-full[^>]*>(.*?)</p>"));
            if (bDesc.isEmpty()) bDesc = cleanText(firstMatch(body, "data-build-desc[^>]*>(.*?)</p>"));

            String metaBlock = firstMatch(body, "<div\\s+class=\"build_meta\">(.*?)</div>\\s*<div\\s+class=\"build_actions\">");
            if (metaBlock.isEmpty()) metaBlock = body;

            String ver = cleanText(firstMatch(metaBlock, "<span>([^<]+)</span>"));
            String size = cleanText(firstMatch(metaBlock, "<span>[^<]+</span>\\s*<span>([^<]+)</span>"));
            String androidMin = cleanText(firstMatch(metaBlock, "<span>Android</span>\\s*<b>([^<]+)</b>"));
            String abis = "";
            Matcher abiM = Pattern.compile("<span>(arm64-v8a|armeabi-v7a|x86_64|x86|universal)</span>").matcher(metaBlock);
            StringBuilder abiSb = new StringBuilder();
            while (abiM.find()) {
                if (abiSb.length() > 0) abiSb.append(" · ");
                abiSb.append(abiM.group(1));
            }
            abis = abiSb.toString();

            int likes = parseIntSafe(firstMatch(tail, "data-like-count[^>]*>(\\d+)<"), 0);
            String low = (bTitle + " " + bDesc).toLowerCase();
            boolean isOrig = low.contains("оригинал") || low.contains("original");
            boolean isCommunity = !author.isEmpty() && !author.toLowerCase().contains("shaman") && !author.toLowerCase().contains("androeed") && !isOrig;

            JSONObject b = new JSONObject();
            b.put("downloadId", dlId);
            b.put("title", bTitle.isEmpty() ? ("Сборка " + ver) : bTitle);
            b.put("author", author);
            b.put("date", date);
            b.put("desc", bDesc);
            b.put("version", ver);
            b.put("size", size);
            b.put("abis", abis);
            b.put("androidMin", androidMin);
            b.put("likes", likes);
            b.put("isOriginal", isOrig);
            b.put("isMod", !isOrig);
            b.put("isVerified", !isCommunity);
            builds.put(b);
        }

        // Also check community scope if builds were empty or small
        if (builds.length() == 0) {
            Matcher fallbackDl = Pattern.compile("href=\"/download\\?id=([A-Za-z0-9_-]+)\"").matcher(html);
            if (fallbackDl.find()) {
                JSONObject b = new JSONObject();
                b.put("downloadId", fallbackDl.group(1));
                b.put("title", title + " APK");
                b.put("version", cleanText(firstMatch(html, "<span[^>]*>v([0-9][^<]+)</span>")));
                b.put("size", "");
                b.put("isOriginal", false);
                b.put("isMod", true);
                b.put("isVerified", true);
                builds.put(b);
            }
        }

        detail.put("builds", builds);
        return detail;
    }

    public static String resolveDownloadUrl(String downloadId) throws Exception {
        String dlPageUrl = BASE + "/download?id=" + URLEncoder.encode(downloadId, "UTF-8") + "&lang=ru";
        String html = httpGet(dlPageUrl, BASE + "/");
        String goRel = firstMatch(html, "href=\"(/go\\?t=[^\"]+)\"");
        if (goRel.isEmpty()) throw new Exception("Ссылка на файл не найдена на странице загрузки.");
        String goUrl = BASE + cleanText(goRel);

        HttpURLConnection conn = (HttpURLConnection) new URL(goUrl).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Referer", dlPageUrl);
        int code = conn.getResponseCode();
        String location = conn.getHeaderField("Location");
        conn.disconnect();

        if (location != null && !location.isEmpty()) {
            return location;
        }

        // Fallback: decode token payload url|ts|id if needed
        String tok = firstMatch(goRel, "t=([A-Za-z0-9_+/=-]+)");
        if (!tok.isEmpty()) {
            tok = tok.replace('-', '+').replace('_', '/');
            while (tok.length() % 4 != 0) tok += "=";
            String decoded = new String(Base64.decode(tok, Base64.DEFAULT), StandardCharsets.UTF_8);
            int pipe = decoded.indexOf('|');
            if (pipe > 0 && decoded.startsWith("http")) {
                return decoded.substring(0, pipe);
            }
        }
        throw new Exception("Сервер не вернул прямой URL загрузки (HTTP " + code + ").");
    }

    private static String absUrl(String u) {
        if (u == null || u.isEmpty()) return "";
        if (u.startsWith("http://") || u.startsWith("https://")) return u;
        return BASE + (u.startsWith("/") ? "" : "/") + u;
    }

    private static String deriveIconFromPoster(String poster) {
        if (poster.contains("/poster/") && poster.contains("_poster")) {
            return poster.replace("/poster/", "/ico/").replaceFirst("_poster[^.]*\\.", "_ico-w200-q50.");
        }
        return poster;
    }

    private static String derivePosterFromIcon(String icon) {
        if (icon.contains("/ico/") && icon.contains("_ico")) {
            return icon.replace("/ico/", "/poster/").replaceFirst("_ico[^.]*\\.", "_poster-maxw1000-q50.");
        }
        return icon;
    }

    private static String firstMatch(String text, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static String unescapeJsonString(String s) {
        return s.replace("\\\"", "\"").replace("\\/", "/").replace("\\n", " ").trim();
    }

    public static String cleanText(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?i)<br\\s*/?>", "\n")
                       .replaceAll("<[^>]+>", " ")
                       .replace("&amp;", "&")
                       .replace("&quot;", "\"")
                       .replace("&#039;", "'")
                       .replace("&apos;", "'")
                       .replace("&lt;", "<")
                       .replace("&gt;", ">")
                       .replace("&nbsp;", " ");
        return s.replaceAll("[ \\t\\r]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
    }
}
