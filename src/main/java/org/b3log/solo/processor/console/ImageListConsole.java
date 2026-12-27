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
package org.b3log.solo.processor.console;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Keys;
import org.b3log.latke.Latkes;
import org.b3log.latke.http.FileUpload;
import org.b3log.latke.http.Request;
import org.b3log.latke.http.RequestContext;
import org.b3log.latke.http.renderer.JsonRenderer;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.ioc.Singleton;
import org.b3log.solo.model.Article;
import org.b3log.solo.model.ImageInfo;
import org.b3log.solo.repository.ArticleRepository;
import org.b3log.solo.service.ImageInfoMgmtService;
import org.b3log.solo.service.ImageTaskService;
import org.b3log.solo.util.Solos;
import org.b3log.solo.util.StatusCodes;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Image management console request processing.
 *
 * @author maxf
 * @since 4.6.0
 */
@Singleton
public class ImageListConsole {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(ImageListConsole.class);

    /**
     * Image info management service.
     */
    @Inject
    private ImageInfoMgmtService imageInfoMgmtService;

    /**
     * Image task service.
     */
    @Inject
    private ImageTaskService imageTaskService;

    /**
     * Article repository.
     */
    @Inject
    private ArticleRepository articleRepository;

    /**
     * Gets all image info records.
     *
     * @param context the specified context
     */
    public void getImages(final RequestContext context) {
        final JsonRenderer renderer = new JsonRenderer();
        context.setRenderer(renderer);
        final JSONObject ret = new JSONObject();
        renderer.setJSONObject(ret);

        try {
            final int requestedPage = parsePositiveInt(context.param("page"), 1);
            final int requestedSize = parsePositiveInt(context.param("pageSize"), 20);
            final JSONObject queryResult = imageInfoMgmtService.queryImages(
                    requestedPage,
                    Math.min(100, Math.max(1, requestedSize)),
                    context.param("imageBed"),
                    context.param("status"),
                    context.param("articleId"),
                    context.param("sort"));
            final JSONArray rawImages = queryResult.optJSONArray("images");
            final Map<String, JSONObject> articleMetas = loadArticleMetas();
            final JSONArray images = new JSONArray();
            for (int i = 0; null != rawImages && i < rawImages.length(); i++) {
                final JSONObject image = rawImages.optJSONObject(i);
                if (null == image) {
                    continue;
                }
                final JSONObject item = new JSONObject();
                item.put(Keys.OBJECT_ID, image.optString(Keys.OBJECT_ID));
                item.put(ImageInfo.ID, image.optInt(ImageInfo.ID));
                final String articleIds = image.optString(ImageInfo.ARTICLE_ID, "");
                final JSONObject articleMeta = articleMeta(articleIds, articleMetas);
                item.put(ImageInfo.ARTICLE_ID, articleIds);
                item.put("articleTitle", articleMeta.optString("title", articleIds));
                item.put("articlePermalink", articleMeta.optString("permalink", ""));
                item.put("articleDraft", articleMeta.optBoolean("draft", false));
                item.put("articles", articleMetas(articleIds, articleMetas));
                item.put(ImageInfo.LOCAL_URL, image.optString(ImageInfo.LOCAL_URL, ""));
                item.put(ImageInfo.CLOUD_URLS, image.optString(ImageInfo.CLOUD_URLS, ""));
                item.put(ImageInfo.UPLOAD_TIME, image.optLong(ImageInfo.UPLOAD_TIME, 0L));
                item.put(ImageInfo.USED_URL, image.optString(ImageInfo.USED_URL, ""));
                item.put(ImageInfo.REMARK, image.optString(ImageInfo.REMARK, ""));
                item.put(ImageInfo.USED, image.optBoolean(ImageInfo.USED, false));
                images.put(item);
            }
            ret.put(Keys.CODE, StatusCodes.SUCC);
            ret.put("images", images);
            ret.put("page", queryResult.optInt("page", 1));
            ret.put("pageSize", queryResult.optInt("pageSize", 20));
            ret.put("total", queryResult.optLong("total", 0L));
            ret.put("pageCount", queryResult.optInt("pageCount", 1));
            ret.put("imageBed", Solos.getImageBed());
            ret.put("bedTypes", queryResult.optJSONArray("bedTypes"));
            final String defaultLocalDomain = getDefaultLocalDomain(context);
            ret.put("defaultLocalDomain", defaultLocalDomain);
            ret.put("imageBedDomains", imageInfoMgmtService.getImageBedDomains(defaultLocalDomain));
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Gets image list failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "获取图片列表失败");
        }
    }

    /**
     * Handles image management actions.
     * <p>
     * Request JSON: {@code {"action": "uploadCloud|downloadLocal|delete|remark|checkUsage|switchAll|switchImages", ...}}
     * </p>
     *
     * @param context the specified context
     */
    public void updateImages(final RequestContext context) {
        final JsonRenderer renderer = new JsonRenderer();
        context.setRenderer(renderer);
        final JSONObject ret = new JSONObject();
        renderer.setJSONObject(ret);

        try {
            final JSONObject requestJSON = context.requestJSON();
            final String action = StringUtils.trim(requestJSON.optString("action", ""));
            if ("checkUsage".equals(action)) {
                ret.put(Keys.CODE, StatusCodes.SUCC);
                copyInto(ret, imageInfoMgmtService.checkUsage());
                return;
            }
            if ("switchAll".equals(action)) {
                final JSONObject result = imageTaskService.startSwitchAll(
                        StringUtils.trim(requestJSON.optString("target", "")),
                        Solos.getCurrentUser(context),
                        Latkes.getServerScheme(),
                        Latkes.getServerHost(),
                        Latkes.getServerPort());
                ret.put(Keys.CODE, result.optBoolean("succ", false) ? StatusCodes.SUCC : StatusCodes.ERR);
                copyInto(ret, result);
                return;
            }
            if ("fixImages".equals(action)) {
                final JSONObject domains = requestJSON.optJSONObject("domains");
                final JSONObject result = imageInfoMgmtService.fixImages(domains, getDefaultLocalDomain(context));
                ret.put(Keys.CODE, result.optBoolean("succ", false) ? StatusCodes.SUCC : StatusCodes.ERR);
                copyInto(ret, result);
                return;
            }
            if ("switchImages".equals(action)) {
                final JSONObject result = imageInfoMgmtService.switchImages(
                        StringUtils.trim(requestJSON.optString(Keys.OBJECT_ID, "")),
                        StringUtils.trim(requestJSON.optString("target", "")),
                        StringUtils.trim(requestJSON.optString("scope", "single")),
                        Solos.getCurrentUser(context));
                ret.put(Keys.CODE, result.optBoolean("succ", false) ? StatusCodes.SUCC : StatusCodes.ERR);
                copyInto(ret, result);
                return;
            }

            final String oId = StringUtils.trim(requestJSON.optString(Keys.OBJECT_ID, ""));
            final JSONObject result;
            switch (action) {
                case "uploadCloud":
                    result = imageInfoMgmtService.uploadToCloud(oId, Solos.getCurrentUser(context));
                    break;
                case "downloadLocal":
                    result = imageInfoMgmtService.downloadToLocal(oId);
                    break;
                case "delete":
                    result = imageInfoMgmtService.deleteImage(oId);
                    break;
                case "remark":
                    result = imageInfoMgmtService.updateRemark(oId, requestJSON.optString(ImageInfo.REMARK, ""));
                    break;
                default:
                    result = new JSONObject().put("succ", false).put("msg", "未知的操作类型");
                    break;
            }
            ret.put(Keys.CODE, result.optBoolean("succ", false) ? StatusCodes.SUCC : StatusCodes.ERR);
            copyInto(ret, result);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Updates images failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "操作失败");
        }
    }

    /**
     * Gets recent asynchronous image tasks.
     *
     * @param context the specified context
     */
    public void getImageTasks(final RequestContext context) {
        final JsonRenderer renderer = new JsonRenderer();
        context.setRenderer(renderer);
        final JSONObject ret = new JSONObject();
        renderer.setJSONObject(ret);
        try {
            final JSONObject result = imageTaskService.getTasks();
            ret.put(Keys.CODE, StatusCodes.SUCC);
            copyInto(ret, result);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Gets image tasks failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "获取任务状态失败");
        }
    }

    /**
     * Uploads images to the image bed selected in image bed settings.
     *
     * @param context the specified context
     */
    public void uploadImages(final RequestContext context) {
        final JsonRenderer renderer = new JsonRenderer();
        context.setRenderer(renderer);
        final JSONObject ret = new JSONObject();
        renderer.setJSONObject(ret);

        try {
            final JSONObject currentUser = Solos.getCurrentUser(context);
            if (null == currentUser) {
                ret.put(Keys.CODE, StatusCodes.ERR);
                ret.put(Keys.MSG, "请先登录后台");
                return;
            }
            final Request request = context.getRequest();
            List<FileUpload> files = request.getFileUploads("file");
            if (null == files || files.isEmpty()) {
                files = request.getFileUploads("files");
            }
            if (null == files || files.isEmpty()) {
                files = request.getFileUploads("file[]");
            }
            if (null == files || files.isEmpty()) {
                files = request.getFileUploads("files[]");
            }
            final JSONObject result = imageInfoMgmtService.uploadImages(files, currentUser);
            ret.put(Keys.CODE, result.optBoolean("succ", false) ? StatusCodes.SUCC : StatusCodes.ERR);
            copyInto(ret, result);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Uploads images failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, "上传失败");
        }
    }

    private static int parsePositiveInt(final String raw, final int defaultValue) {
        try {
            return Math.max(1, Integer.parseInt(StringUtils.trim(raw)));
        } catch (final Exception e) {
            return defaultValue;
        }
    }

    private static String getDefaultLocalDomain(final RequestContext context) {
        String host = context.header("Host");
        if (StringUtils.isBlank(host)) {
            host = Latkes.getServerHost();
        }
        host = StringUtils.trim(StringUtils.lowerCase(host));
        if (StringUtils.isNotBlank(host)) {
            if (host.startsWith("[")) {
                final int end = host.indexOf(']');
                if (end > 0) {
                    return host.substring(1, end);
                }
            }
            final int colonIdx = host.indexOf(':');
            if (colonIdx >= 0) {
                host = host.substring(0, colonIdx);
            }
        }
        return StringUtils.defaultIfBlank(host, "localhost");
    }

    private static void copyInto(final JSONObject target, final JSONObject source) {
        for (final String key : source.keySet()) {
            target.put(key, source.opt(key));
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, JSONObject> loadArticleMetas() {
        final Map<String, JSONObject> ret = new HashMap<>();
        try {
            final JSONObject result = articleRepository.get(new org.b3log.latke.repository.Query().setPage(1, 100000));
            final Object raw = result.opt(Keys.RESULTS);
            if (raw instanceof java.util.List) {
                for (final JSONObject article : (java.util.List<JSONObject>) raw) {
                    final JSONObject meta = new JSONObject();
                    meta.put("title", article.optString(Article.ARTICLE_TITLE));
                    meta.put("permalink", article.optString(Article.ARTICLE_PERMALINK));
                    meta.put("draft", Article.ARTICLE_STATUS_C_DRAFT == article.optInt(Article.ARTICLE_STATUS));
                    ret.put(article.optString(Keys.OBJECT_ID), meta);
                }
            }
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Loads article metas for image list failed", e);
        }
        return ret;
    }

    private static JSONArray articleMetas(final String articleIds, final Map<String, JSONObject> metas) {
        final JSONArray ret = new JSONArray();
        if (StringUtils.isBlank(articleIds)) {
            return ret;
        }
        for (final String id : StringUtils.split(articleIds, ";")) {
            final String trimmed = StringUtils.trim(id);
            final JSONObject meta = metas.get(trimmed);
            if (null == meta || StringUtils.isBlank(meta.optString("title"))) {
                continue;
            }
            final JSONObject item = new JSONObject();
            item.put("oId", trimmed);
            item.put("title", meta.optString("title"));
            item.put("permalink", meta.optString("permalink", ""));
            item.put("draft", meta.optBoolean("draft", false));
            ret.put(item);
        }
        return ret;
    }

    private static JSONObject articleMeta(final String articleIds, final Map<String, JSONObject> metas) {
        if (StringUtils.isBlank(articleIds)) {
            return new JSONObject();
        }
        for (final String id : StringUtils.split(articleIds, ";")) {
            final JSONObject meta = metas.get(StringUtils.trim(id));
            if (null != meta && StringUtils.isNotBlank(meta.optString("title"))) {
                return meta;
            }
        }
        return new JSONObject();
    }
}
