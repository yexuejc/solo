/*
 * Solo - A small and beautiful blogging system written in Java.
 * Copyright (c) 2010-present, b3log.org
 *
 * Solo is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 *         http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND, EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT, MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 * See the Mulan PSL v2 for more details.
 */
package org.b3log.solo.service;

import jodd.http.HttpRequest;
import jodd.http.HttpResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Latkes;
import org.b3log.latke.Keys;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.repository.jdbc.util.Connections;
import org.b3log.latke.service.annotation.Service;
import org.b3log.solo.cache.ArticleCache;
import org.b3log.solo.model.Article;
import org.b3log.solo.model.Common;
import org.b3log.solo.model.Option;
import org.b3log.solo.util.Solos;
import org.b3log.solo.util.StatusCodes;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Article view count and comment count statistics service.
 * <p>
 * Article view counts are stored in {@code b3_solo_article.articleViewCount} and incremented locally through an
 * atomic SQL update. Comment counts are cached in {@code b3_solo_article.articleCommentCount}. Historical counts
 * from ld246 (uvstat views and vcomment comment counts) are merged into the local columns and remembered in
 * {@code articleViewCountLd} / {@code articleCommentCountLd} so that merging is idempotent and never loses local
 * increments.
 * </p>
 *
 * @author maxf
 * @since 4.6.4
 */
@Service
public class ArticleStatService {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(ArticleStatService.class);

    /**
     * Default ld246 base URL.
     */
    private static final String DEFAULT_LD_BASE_URL = "https://ld246.com";

    /**
     * System property which overrides the ld246 base URL (used by tests or a self-hosted proxy).
     */
    public static final String LD_BASE_URL_PROPERTY = "solo.ldBaseUrl";

    /**
     * System property which overrides the site base URL used to build ld246 view URLs (used by tests when the local
     * preview host differs from the production host).
     */
    public static final String SITE_BASE_URL_PROPERTY = "solo.stat.siteBase";

    /**
     * Option id which stores the timestamp (millis) before which published articles are eligible for ld246 view count
     * merging. Articles created after this timestamp are counted locally only, because uvstat reports a default
     * placeholder value of {@code 1} for unknown URLs.
     */
    public static final String OPTION_ID_STAT_VIEW_MERGE_CUTOFF = "statViewMergeCutoff";

    /**
     * Maximum allowed interval in minutes for syncing ld246 statistics (7 days).
     */
    public static final int MAX_SYNC_INTERVAL_MINUTES = 10080;

    private static final int CONNECT_TIMEOUT_MS = 5000;

    private static final int READ_TIMEOUT_MS = 15000;

    /**
     * Article cache.
     */
    @Inject
    private ArticleCache articleCache;

    /**
     * Option management service.
     */
    @Inject
    private OptionMgmtService optionMgmtService;

    /**
     * Option query service.
     */
    @Inject
    private OptionQueryService optionQueryService;

    /**
     * View and comment columns definition used by existing databases.
     */
    private static final String[][] STAT_COLUMNS = {
            {"articleViewCount", "INT NOT NULL DEFAULT 0"},
            {"articleViewCountLd", "INT NOT NULL DEFAULT 0"},
            {"articleCommentCount", "INT NOT NULL DEFAULT 0"},
            {"articleCommentCountLd", "INT NOT NULL DEFAULT 0"}
    };

    /**
     * Gets the article table name.
     *
     * @return article table name
     */
    public static String articleTableName() {
        return Latkes.getLocalProperty("jdbc.tablePrefix") + "_article";
    }

    /**
     * Ensures the article statistics columns exist, adding them when missing. Idempotent.
     *
     * @param conn the specified database connection
     * @throws Exception if column creation fails
     */
    public static void ensureColumns(final Connection conn) throws Exception {
        final String table = articleTableName();
        boolean changed = false;
        for (final String[] column : STAT_COLUMNS) {
            if (hasColumn(conn, table, column[0])) {
                continue;
            }
            try (final Statement stmt = conn.createStatement()) {
                stmt.executeUpdate("ALTER TABLE `" + table + "` ADD COLUMN `" + column[0] + "` " + column[1]);
                LOGGER.log(Level.INFO, "Added column [" + column[0] + "] to table [" + table + "]");
                changed = true;
            }
        }
        if (changed) {
            conn.commit();
        }
    }

    private static boolean hasColumn(final Connection conn, final String table, final String column) {
        try (final PreparedStatement ps = conn.prepareStatement("SELECT `" + column + "` FROM `" + table + "` WHERE 1=0")) {
            ps.executeQuery().close();

            return true;
        } catch (final Exception e) {
            return false;
        }
    }

    /**
     * Recognizes the view merge cutoff option, storing the current timestamp when it does not exist yet.
     * <p>
     * Called once during the upgrade to 4.6.4, before the first ld246 merge. Published articles created before the
     * cutoff are merged with ld246 uvstat values, later articles are counted locally only.
     * </p>
     */
    public void initViewMergeCutoffIfAbsent() {
        try {
            if (null != optionQueryService.getOptionById(OPTION_ID_STAT_VIEW_MERGE_CUTOFF)) {
                return;
            }
            final JSONObject option = new JSONObject();
            option.put(Keys.OBJECT_ID, OPTION_ID_STAT_VIEW_MERGE_CUTOFF);
            option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_STATISTIC);
            option.put(Option.OPTION_VALUE, String.valueOf(System.currentTimeMillis()));
            optionMgmtService.addOrUpdateOption(option);
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Initializes view merge cutoff option failed", e);
        }
    }

    private long getViewMergeCutoff() {
        try {
            final JSONObject option = optionQueryService.getOptionById(OPTION_ID_STAT_VIEW_MERGE_CUTOFF);
            if (null == option) {
                return 0L;
            }

            return Long.parseLong(StringUtils.trimToEmpty(option.optString(Option.OPTION_VALUE)));
        } catch (final Exception e) {
            return 0L;
        }
    }

    /**
     * Gets the configured interval in minutes for syncing ld246 article statistics.
     * <p>
     * {@code 0} means the scheduled sync is disabled. Missing or invalid values fall back to the default of 360
     * minutes (6 hours).
     * </p>
     *
     * @return sync interval in minutes, between 0 and {@link #MAX_SYNC_INTERVAL_MINUTES}
     */
    public int getSyncIntervalMinutes() {
        try {
            final JSONObject option = optionQueryService.getOptionById(Option.ID_C_STAT_SYNC_INTERVAL_MINUTES);
            if (null == option) {
                return normalizeSyncIntervalMinutes(null);
            }

            return normalizeSyncIntervalMinutes(option.optString(Option.OPTION_VALUE));
        } catch (final Exception e) {
            return normalizeSyncIntervalMinutes(null);
        }
    }

    /**
     * Normalizes the specified sync interval input (minutes).
     *
     * @param input the specified input
     * @return integer between 0 and {@link #MAX_SYNC_INTERVAL_MINUTES}, or the default 360 if the input is invalid
     */
    public static int normalizeSyncIntervalMinutes(final String input) {
        final int defaultMinutes = Integer.parseInt(Option.DefaultPreference.DEFAULT_STAT_SYNC_INTERVAL_MINUTES);
        try {
            final int minutes = Integer.parseInt(StringUtils.trimToEmpty(input));
            if (minutes < 0) {
                return defaultMinutes;
            }

            return Math.min(MAX_SYNC_INTERVAL_MINUTES, minutes);
        } catch (final Exception e) {
            return defaultMinutes;
        }
    }

    /**
     * Ensures the preference option storing the ld246 statistics sync interval exists (idempotent).
     */
    public void ensureSyncIntervalOptionIfAbsent() {
        try {
            if (null != optionQueryService.getOptionById(Option.ID_C_STAT_SYNC_INTERVAL_MINUTES)) {
                return;
            }
            final JSONObject option = new JSONObject();
            option.put(Keys.OBJECT_ID, Option.ID_C_STAT_SYNC_INTERVAL_MINUTES);
            option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_PREFERENCE);
            option.put(Option.OPTION_VALUE, Option.DefaultPreference.DEFAULT_STAT_SYNC_INTERVAL_MINUTES);
            optionMgmtService.addOrUpdateOption(option);
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Initializes stat sync interval option failed", e);
        }
    }

    /**
     * Gets article view counts and comment counts in one request.
     *
     * @param urlItems the specified URL items, each item is {@code {"url": "..."}}
     * @param idItems  the specified article id items, each item is {@code {"id": "..."}}
     * @return JSON result with {@code data.views} and {@code data.comments}
     */
    public JSONObject getStats(final JSONArray urlItems, final JSONArray idItems) {
        final JSONObject viewResult = getViewCounts(urlItems);
        final JSONObject commentResult = getCommentCounts(idItems);
        final JSONObject ret = new JSONObject();
        final boolean ok = 0 == viewResult.optInt(Keys.CODE, -1) && 0 == commentResult.optInt(Keys.CODE, -1);
        ret.put(Keys.CODE, ok ? StatusCodes.SUCC : StatusCodes.ERR);
        ret.put(Keys.MSG, ok ? "" : StringUtils.defaultIfBlank(viewResult.optString(Keys.MSG),
                commentResult.optString(Keys.MSG)));
        final JSONObject data = new JSONObject();
        final JSONObject views = viewResult.optJSONObject(Common.DATA);
        final JSONObject comments = commentResult.optJSONObject(Common.DATA);
        data.put("views", null == views ? new JSONObject() : views);
        data.put("comments", null == comments ? new JSONObject() : comments);
        ret.put(Common.DATA, data);

        return ret;
    }

    /**
     * Gets view counts for the specified URL items.
     * <p>
     * Each item is {@code {"url": "https://www.example.com/articles/1.html"}}. The site root URL returns the total
     * view count of all published articles. Unknown URLs are omitted from the result.
     * </p>
     *
     * @param items the specified URL items
     * @return JSON result, for example {@code {"code": 0, "data": {"https://www.example.com/a.html": 12}}}
     */
    public JSONObject getViewCounts(final JSONArray items) {
        final JSONObject ret = new JSONObject();
        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, "");
        final JSONObject data = new JSONObject();
        ret.put(Common.DATA, data);
        if (null == items || 0 == items.length()) {
            return ret;
        }

        final Map<String, Integer> counts = new HashMap<>();
        long total = 0;
        try (final Connection conn = Connections.getConnection();
             final Statement stmt = conn.createStatement();
             final ResultSet rs = stmt.executeQuery("SELECT articlePermalink, articleViewCount FROM `" +
                     articleTableName() + "` WHERE articleStatus = " + Article.ARTICLE_STATUS_C_PUBLISHED)) {
            while (rs.next()) {
                final String key = normalizeRelativePath(rs.getString(1));
                final int count = Math.max(0, rs.getInt(2));
                counts.put(key, count);
                total += count;
            }
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Loads article view counts failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "获取浏览数失败");
            return ret;
        }

        for (int i = 0; i < items.length(); i++) {
            final JSONObject item = items.optJSONObject(i);
            if (null == item) {
                continue;
            }
            final String urlKey = normalizeURLKey(item.optString("url"));
            if (StringUtils.isBlank(urlKey)) {
                continue;
            }
            final String path = pathOf(urlKey);
            if ("/".equals(path)) {
                data.put(urlKey, total);
                continue;
            }
            final Integer count = counts.get(path);
            if (null != count) {
                data.put(urlKey, count);
            }
        }

        return ret;
    }

    /**
     * Gets comment counts for the specified article id items.
     *
     * @param items the specified article id items, each item is {@code {"id": "articleId"}}
     * @return JSON result, for example {@code {"code": 0, "data": {"123456": 2}}}
     */
    public JSONObject getCommentCounts(final JSONArray items) {
        final JSONObject ret = new JSONObject();
        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, "");
        final JSONObject data = new JSONObject();
        ret.put(Common.DATA, data);
        if (null == items || 0 == items.length()) {
            return ret;
        }

        final Map<String, Integer> counts = new HashMap<>();
        try (final Connection conn = Connections.getConnection();
             final Statement stmt = conn.createStatement();
             final ResultSet rs = stmt.executeQuery("SELECT oId, articleCommentCount FROM `" +
                     articleTableName() + "` WHERE articleStatus = " + Article.ARTICLE_STATUS_C_PUBLISHED)) {
            while (rs.next()) {
                counts.put(rs.getString(1), Math.max(0, rs.getInt(2)));
            }
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Loads article comment counts failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "获取评论数失败");
            return ret;
        }

        for (int i = 0; i < items.length(); i++) {
            final JSONObject item = items.optJSONObject(i);
            if (null == item) {
                continue;
            }
            final String id = StringUtils.trimToEmpty(item.optString("id"));
            if (StringUtils.isBlank(id)) {
                continue;
            }
            final Integer count = counts.get(id);
            if (null != count) {
                data.put(id, count);
            }
        }

        return ret;
    }

    /**
     * Increments the view count of the published article matching the specified URL (or path).
     * <p>
     * Only published articles are counted. URLs which do not match an article (for example the site root or a list
     * page) are ignored and {@code incremented} is {@code false}.
     * </p>
     *
     * @param rawUrl the specified URL or path
     * @return JSON result, for example {@code {"code": 0, "data": {"count": 3, "articleId": "1", "incremented": true}}}
     */
    public JSONObject incrementViewCount(final String rawUrl) {
        final JSONObject ret = new JSONObject();
        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, "");
        final JSONObject data = new JSONObject();
        data.put("count", 0);
        data.put("incremented", false);
        ret.put(Common.DATA, data);
        if (StringUtils.isBlank(rawUrl)) {
            return ret;
        }

        final String path = pathOf(normalizeURLKey(rawUrl));
        if ("/".equals(path)) {
            return ret;
        }

        try (final Connection conn = Connections.getConnection()) {
            final ArticleStat stat = findByPath(conn, path);
            if (null == stat) {
                return ret;
            }
            try (final PreparedStatement ps = conn.prepareStatement("UPDATE `" + articleTableName() +
                    "` SET articleViewCount = articleViewCount + 1 WHERE oId = ?")) {
                ps.setString(1, stat.oId);
                ps.executeUpdate();
            }
            conn.commit();
            final int count = readInt(conn, "articleViewCount", stat.oId);
            evictCache(stat);
            data.put("count", Math.max(0, count));
            data.put("articleId", stat.oId);
            data.put("incremented", true);
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Increments article view count failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "浏览计数失败");
        }

        return ret;
    }

    /**
     * Increments the comment count of the published article matching the specified article id (or URL).
     * <p>
     * This is an optimistic local increment used after a comment is successfully posted through the vcomment
     * widget. The next ld246 sync merges the remote count without double counting.
     * </p>
     *
     * @param rawIdOrUrl the specified article id or URL
     * @return JSON result, for example {@code {"code": 0, "data": {"id": "1", "count": 3}}}
     */
    public JSONObject incrementCommentCount(final String rawIdOrUrl) {
        return changeCommentCount(rawIdOrUrl, 1);
    }

    /**
     * Decrements the comment count of the published article matching the specified article id (or URL).
     * <p>
     * Used after a comment is successfully removed through the vcomment widget. The count never goes below zero.
     * </p>
     *
     * @param rawIdOrUrl the specified article id or URL
     * @return JSON result, for example {@code {"code": 0, "data": {"id": "1", "count": 2}}}
     */
    public JSONObject decrementCommentCount(final String rawIdOrUrl) {
        return changeCommentCount(rawIdOrUrl, -1);
    }

    private JSONObject changeCommentCount(final String rawIdOrUrl, final int delta) {
        final JSONObject ret = new JSONObject();
        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, "");
        final JSONObject data = new JSONObject();
        ret.put(Common.DATA, data);
        if (StringUtils.isBlank(rawIdOrUrl)) {
            return ret;
        }

        final String raw = StringUtils.trimToEmpty(rawIdOrUrl);
        try (final Connection conn = Connections.getConnection()) {
            ArticleStat stat = findByArticleId(conn, raw);
            if (null == stat) {
                final String path = pathOf(normalizeURLKey(raw));
                if (!"/".equals(path)) {
                    stat = findByPath(conn, path);
                }
            }
            if (null == stat) {
                return ret;
            }
            try (final PreparedStatement ps = conn.prepareStatement("UPDATE `" + articleTableName() +
                    "` SET articleCommentCount = CASE WHEN articleCommentCount + ? < 0 THEN 0 ELSE articleCommentCount + ? END WHERE oId = ?")) {
                ps.setInt(1, delta);
                ps.setInt(2, delta);
                ps.setString(3, stat.oId);
                ps.executeUpdate();
            }
            conn.commit();
            final int count = readInt(conn, "articleCommentCount", stat.oId);
            evictCache(stat);
            data.put("id", stat.oId);
            data.put("count", Math.max(0, count));
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Changes article comment count failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "评论计数失败");
        }

        return ret;
    }

    /**
     * Gets the total view count of all published articles.
     *
     * @return total view count
     */
    public long getTotalViewCount() {
        try (final Connection conn = Connections.getConnection();
             final Statement stmt = conn.createStatement();
             final ResultSet rs = stmt.executeQuery("SELECT COALESCE(SUM(articleViewCount), 0) FROM `" +
                     articleTableName() + "` WHERE articleStatus = " + Article.ARTICLE_STATUS_C_PUBLISHED)) {
            if (rs.next()) {
                return Math.max(0, rs.getLong(1));
            }
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Gets total article view count failed", e);
        }

        return 0;
    }

    /**
     * Merges historical view counts and comment counts from ld246 into local article statistics.
     * <p>
     * The merge is additive and idempotent: local increments made since the last merge are kept, and a remote
     * counter which already covers some local increments does not double count them. Entries which ld246 reports
     * as {@code -1} (or omits) are treated as unavailable and do not modify local data.
     * </p>
     *
     * @return JSON result describing the merge
     */
    public JSONObject syncFromLdCounts() {
        final JSONObject ret = new JSONObject();
        ret.put("succ", false);
        ret.put("skipped", false);
        if (!isSyncAllowed()) {
            ret.put("skipped", true);
            ret.put("succ", true);
            ret.put("msg", "本地或内网环境跳过链滴统计合并");
            return ret;
        }

        try {
            final List<ArticleStat> list = loadPublishedStats();
            if (list.isEmpty()) {
                ret.put("succ", true);
                ret.put("total", 0);
                ret.put("viewUpdated", 0);
                ret.put("commentUpdated", 0);
                return ret;
            }

            final String siteBase = StringUtils.removeEnd(StringUtils.defaultIfBlank(
                    System.getProperty(SITE_BASE_URL_PROPERTY), Latkes.getServePath()), "/");
            final String ldBase = StringUtils.removeEnd(StringUtils.defaultIfBlank(
                    System.getProperty(LD_BASE_URL_PROPERTY), DEFAULT_LD_BASE_URL), "/");

            final JSONObject viewRequest = new JSONObject();
            final JSONArray viewItems = new JSONArray();
            for (final ArticleStat stat : list) {
                viewItems.put(new JSONObject().put("count", 0).put("url", viewURLKey(siteBase, stat)));
            }
            viewRequest.put(Common.DATA, viewItems);
            final Map<String, Integer> ldViews = extractLdMap(postLdJson(ldBase + "/uvstat/get", viewRequest, siteBase));

            final JSONObject commentRequest = new JSONObject();
            final JSONArray commentItems = new JSONArray();
            for (final ArticleStat stat : list) {
                commentItems.put(new JSONObject().put("count", 0).put("id", stat.oId));
            }
            commentRequest.put(Common.DATA, commentItems);
            final Map<String, Integer> ldComments = extractLdMap(postLdJson(ldBase + "/apis/vcomment/count", commentRequest, siteBase));

            int viewUpdated = 0;
            int commentUpdated = 0;
            int viewAvailable = 0;
            int commentAvailable = 0;
            final long cutoff = getViewMergeCutoff();
            try (final Connection conn = Connections.getConnection()) {
                for (final ArticleStat stat : list) {
                    final Integer ldView = null == ldViews ? null : ldViews.get(viewURLKey(siteBase, stat));
                    if (null != ldView && ldView >= 0 && cutoff > 0 && stat.created <= cutoff) {
                        viewAvailable++;
                        final int[] merged = mergeValue(stat.viewCount, stat.viewLd, ldView);
                        if (merged[0] != stat.viewCount || merged[1] != stat.viewLd) {
                            try (final PreparedStatement ps = conn.prepareStatement("UPDATE `" + articleTableName() +
                                    "` SET articleViewCount = ?, articleViewCountLd = ? WHERE oId = ?")) {
                                ps.setInt(1, merged[0]);
                                ps.setInt(2, merged[1]);
                                ps.setString(3, stat.oId);
                                ps.executeUpdate();
                            }
                            evictCache(stat);
                            viewUpdated++;
                        }
                    }

                    final Integer ldComment = null == ldComments ? null : ldComments.get(stat.oId);
                    if (null != ldComment && ldComment >= 0) {
                        commentAvailable++;
                        final int[] merged = mergeValue(stat.commentCount, stat.commentLd, ldComment);
                        if (merged[0] != stat.commentCount || merged[1] != stat.commentLd) {
                            try (final PreparedStatement ps = conn.prepareStatement("UPDATE `" + articleTableName() +
                                    "` SET articleCommentCount = ?, articleCommentCountLd = ? WHERE oId = ?")) {
                                ps.setInt(1, merged[0]);
                                ps.setInt(2, merged[1]);
                                ps.setString(3, stat.oId);
                                ps.executeUpdate();
                            }
                            evictCache(stat);
                            commentUpdated++;
                        }
                    }
                }
                conn.commit();
            }

            final long totalViews = getTotalViewCount();
            updateStatisticBlogViewCountOption(totalViews);

            ret.put("succ", true);
            ret.put("total", list.size());
            ret.put("viewAvailable", viewAvailable);
            ret.put("viewUpdated", viewUpdated);
            ret.put("commentAvailable", commentAvailable);
            ret.put("commentUpdated", commentUpdated);
            ret.put("totalViews", totalViews);
            LOGGER.log(Level.INFO, "Synced article stats from ld246 [articles=" + list.size() +
                    ", viewAvailable=" + viewAvailable + ", viewUpdated=" + viewUpdated +
                    ", commentAvailable=" + commentAvailable + ", commentUpdated=" + commentUpdated + "]");
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Syncs article stats from ld246 failed", e);
            ret.put(Keys.MSG, "合并链滴统计失败：" + e.getMessage());
        }

        return ret;
    }

    /**
     * Merges one counter value.
     *
     * @param total   current local total
     * @param base    last merged ld246 baseline
     * @param ldValue new ld246 value
     * @return array of {@code [newTotal, newBase]}
     */
    static int[] mergeValue(final int total, final int base, final int ldValue) {
        final int localDelta = Math.max(0, total - base);
        final int covered = Math.max(0, ldValue - base);
        final int remainingDelta = Math.max(0, localDelta - covered);

        return new int[]{ldValue + remainingDelta, ldValue};
    }

    /**
     * Checks whether ld246 sync is allowed in the current environment.
     *
     * @return {@code true} if sync is allowed
     */
    static boolean isSyncAllowed() {
        if (StringUtils.isNotBlank(System.getProperty(LD_BASE_URL_PROPERTY)) ||
                StringUtils.isNotBlank(System.getProperty(SITE_BASE_URL_PROPERTY))) {
            return true;
        }
        final String host = StringUtils.trimToEmpty(Latkes.getServerHost()).toLowerCase(Locale.ROOT);
        if (StringUtils.isBlank(host) || "localhost".equals(host) || "0.0.0.0".equals(host) ||
                "::1".equals(host) || "[::1]".equals(host) || host.endsWith(".localhost")) {
            return false;
        }
        if (host.matches("^(127\\.|10\\.|192\\.168\\.|172\\.(1[6-9]|2[0-9]|3[01])\\.).*")) {
            return false;
        }

        return true;
    }

    private Map<String, Integer> extractLdMap(final JSONObject response) {
        if (null == response || 0 != response.optInt(Keys.CODE, -1)) {
            return null;
        }
        final JSONObject data = response.optJSONObject(Common.DATA);
        if (null == data) {
            return null;
        }
        final Map<String, Integer> ret = new HashMap<>();
        for (final String key : data.keySet()) {
            ret.put(key, data.optInt(key, -1));
        }

        return ret;
    }

    private JSONObject postLdJson(final String url, final JSONObject body, final String referer) {
        HttpResponse res = null;
        try {
            final String refererBase = StringUtils.removeEnd(StringUtils.defaultIfBlank(referer, ""), "/");
            final HttpRequest request = HttpRequest.post(url).
                    header("User-Agent", Solos.USER_AGENT).
                    header("Accept", "application/json").
                    header("Origin", refererBase).
                    header("Referer", refererBase + "/").
                    connectionTimeout(CONNECT_TIMEOUT_MS).timeout(READ_TIMEOUT_MS).
                    body(body.toString().getBytes(StandardCharsets.UTF_8), "application/json; charset=UTF-8");
            res = request.send();
            res.charset("UTF-8");
            final int status = res.statusCode();
            if (200 != status) {
                LOGGER.log(Level.WARN, "ld246 statistics request failed [url=" + url + ", status=" + status + "]");
                return null;
            }
            return new JSONObject(res.bodyText());
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "ld246 statistics request failed [url=" + url + ", msg=" + e.getMessage() + "]");
            return null;
        } finally {
            if (null != res) {
                res.close();
            }
        }
    }

    private List<ArticleStat> loadPublishedStats() throws Exception {
        final List<ArticleStat> ret = new ArrayList<>();
        try (final Connection conn = Connections.getConnection();
             final Statement stmt = conn.createStatement();
             final ResultSet rs = stmt.executeQuery("SELECT oId, articlePermalink, articleViewCount, articleViewCountLd, " +
                     "articleCommentCount, articleCommentCountLd, articleCreated FROM `" + articleTableName() +
                     "` WHERE articleStatus = " + Article.ARTICLE_STATUS_C_PUBLISHED)) {
            while (rs.next()) {
                ret.add(readStat(rs));
            }
        }

        return ret;
    }

    private ArticleStat findByPath(final Connection conn, final String path) throws Exception {
        try (final Statement stmt = conn.createStatement();
             final ResultSet rs = stmt.executeQuery("SELECT oId, articlePermalink, articleViewCount, articleViewCountLd, " +
                     "articleCommentCount, articleCommentCountLd, articleCreated FROM `" + articleTableName() +
                     "` WHERE articleStatus = " + Article.ARTICLE_STATUS_C_PUBLISHED)) {
            while (rs.next()) {
                final ArticleStat stat = readStat(rs);
                if (path.equals(normalizeRelativePath(stat.permalink))) {
                    return stat;
                }
            }
        }

        return null;
    }

    private ArticleStat findByArticleId(final Connection conn, final String articleId) throws Exception {
        try (final PreparedStatement ps = conn.prepareStatement("SELECT oId, articlePermalink, articleViewCount, " +
                "articleViewCountLd, articleCommentCount, articleCommentCountLd, articleCreated FROM `" + articleTableName() +
                "` WHERE oId = ? AND articleStatus = ?")) {
            ps.setString(1, articleId);
            ps.setInt(2, Article.ARTICLE_STATUS_C_PUBLISHED);
            try (final ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return readStat(rs);
                }
            }
        }

        return null;
    }

    private static ArticleStat readStat(final ResultSet rs) throws Exception {
        final ArticleStat ret = new ArticleStat();
        ret.oId = rs.getString(1);
        ret.permalink = StringUtils.defaultString(rs.getString(2));
        ret.viewCount = rs.getInt(3);
        ret.viewLd = rs.getInt(4);
        ret.commentCount = rs.getInt(5);
        ret.commentLd = rs.getInt(6);
        ret.created = rs.getLong(7);

        return ret;
    }

    private int readInt(final Connection conn, final String column, final String oId) throws Exception {
        try (final PreparedStatement ps = conn.prepareStatement("SELECT `" + column + "` FROM `" + articleTableName() +
                "` WHERE oId = ?")) {
            ps.setString(1, oId);
            try (final ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        }

        return 0;
    }

    private void evictCache(final ArticleStat stat) {
        articleCache.removeArticle(stat.oId, stat.permalink);
    }

    private void updateStatisticBlogViewCountOption(final long totalViews) {
        try {
            final JSONObject option = new JSONObject();
            option.put(Keys.OBJECT_ID, Option.ID_C_STATISTIC_BLOG_VIEW_COUNT);
            option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_STATISTIC);
            option.put(Option.OPTION_VALUE, String.valueOf(totalViews));
            optionMgmtService.addOrUpdateOption(option);
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Updates statistic blog view count option failed", e);
        }
    }

    private static String viewURLKey(final String siteBase, final ArticleStat stat) {
        return (siteBase + (StringUtils.startsWith(stat.permalink, "/") ? stat.permalink : "/" + stat.permalink))
                .toLowerCase(Locale.ROOT);
    }

    /**
     * Normalizes a full URL (or URL-like key) for use as a map key.
     *
     * @param rawUrl the specified raw URL
     * @return lower-cased trimmed URL
     */
    static String normalizeURLKey(final String rawUrl) {
        return StringUtils.trimToEmpty(rawUrl).toLowerCase(Locale.ROOT);
    }

    /**
     * Extracts the normalized application path of a full URL or path.
     *
     * @param urlKey the specified URL key
     * @return normalized path, for example {@code /articles/1.html}
     */
    static String pathOf(final String urlKey) {
        String s = StringUtils.trimToEmpty(urlKey);
        final int schemeIdx = s.indexOf("://");
        if (schemeIdx >= 0) {
            final int slashIdx = s.indexOf('/', schemeIdx + 3);
            s = slashIdx >= 0 ? s.substring(slashIdx) : "/";
        }
        final int queryIdx = s.indexOf('?');
        if (queryIdx >= 0) {
            s = s.substring(0, queryIdx);
        }
        final int hashIdx = s.indexOf('#');
        if (hashIdx >= 0) {
            s = s.substring(0, hashIdx);
        }
        s = decodePercent(s);
        final String contextPath = StringUtils.removeEnd(StringUtils.trimToEmpty(Latkes.getContextPath()), "/");
        if (StringUtils.isNotBlank(contextPath) && (s.equals(contextPath) || s.startsWith(contextPath + "/"))) {
            s = s.substring(contextPath.length());
        }

        return normalizeRelativePath(s);
    }

    /**
     * Normalizes an article permalink or path for comparison.
     *
     * @param rawPath the specified raw path
     * @return normalized path, always starting with {@code /}
     */
    static String normalizeRelativePath(final String rawPath) {
        String s = decodePercent(StringUtils.trimToEmpty(rawPath)).toLowerCase(Locale.ROOT);
        if (!s.startsWith("/")) {
            s = "/" + s;
        }
        while (s.length() > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }

        return s;
    }

    private static String decodePercent(final String raw) {
        if (raw.indexOf('%') < 0) {
            return raw;
        }
        try {
            return URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (final Exception e) {
            return raw;
        }
    }

    /**
     * Article statistics row.
     */
    private static final class ArticleStat {

        private String oId;

        private String permalink;

        private int viewCount;

        private int viewLd;

        private int commentCount;

        private int commentLd;

        private long created;
    }
}
