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
import org.b3log.latke.Keys;
import org.b3log.latke.http.FileUpload;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.ioc.Singleton;
import org.b3log.latke.model.User;
import org.b3log.latke.repository.Query;
import org.b3log.latke.repository.RepositoryException;
import org.b3log.latke.repository.SortDirection;
import org.b3log.latke.repository.Transaction;
import org.b3log.latke.util.Ids;
import org.b3log.solo.model.Article;
import org.b3log.solo.model.Common;
import org.b3log.solo.model.ImageInfo;
import org.b3log.solo.model.Option;
import org.b3log.solo.model.UserExt;
import org.b3log.solo.processor.LocalUploadProcessor;
import org.b3log.solo.repository.ArticleRepository;
import org.b3log.solo.repository.ImageInfoRepository;
import org.b3log.solo.util.Solos;
import org.b3log.solo.util.Statics;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Image info management: records uploaded images, syncs article usage, uploads to cloud image bed,
 * downloads to local image bed, and switches article image links between beds.
 *
 * @author maxf
 */
@Singleton
public class ImageInfoMgmtService {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(ImageInfoMgmtService.class);

    /**
     * Matches URLs in article markdown / HTML content.
     */
    private static final Pattern URL_PATTERN = Pattern.compile("(?:https?://|/)[^\\s\"'<>()\\[\\]`]+");

    /**
     * Matches common image file extensions (possibly followed by query string).
     */
    private static final Pattern IMAGE_EXT_PATTERN = Pattern.compile("(?i)\\.(png|jpe?g|gif|webp|bmp|ico|avif)(?:\\?.*)?$");

    /**
     * Label of the cloud image bed (LianDi).
     */
    private static final String CLOUD_LABEL_LD246 = "链滴";

    /**
     * Image info repository.
     */
    @Inject
    private ImageInfoRepository imageInfoRepository;

    /**
     * Article repository.
     */
    @Inject
    private ArticleRepository articleRepository;

    /**
     * Option management service.
     */
    @Inject
    private OptionMgmtService optionMgmtService;

    /**
     * Gets all image info records ordered by auto increment ID descending.
     *
     * @return image info list
     */
    public List<JSONObject> getAll() {
        try {
            final JSONObject result = imageInfoRepository.get(new Query().addSort(ImageInfo.ID, SortDirection.DESCENDING).setPage(1, 100000));
            return results(result);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Gets image info list failed", e);
            return Collections.emptyList();
        }
    }

    /**
     * Queries image info records with filters, sorting and pagination.
     *
     * @param requestedPage     the requested page number, starts from 1
     * @param requestedPageSize the requested page size
     * @param imageBed          the image bed filter: local, ld246 or empty for all
     * @param status            the usage status filter: used, unused or empty for all
     * @param articleId         the article ID keyword filter
     * @param sort              the sort key: id_desc, id_asc, uploadTime_desc, uploadTime_asc
     * @return query result with images, page, pageSize, total and pageCount
     */
    public JSONObject queryImages(final int requestedPage, final int requestedPageSize,
                                  final String imageBed, final String status, final String articleId, final String sort) {
        final int pageSize = Math.min(100, Math.max(1, requestedPageSize));
        final String bedFilter = StringUtils.lowerCase(StringUtils.trim(imageBed));
        final String statusFilter = StringUtils.lowerCase(StringUtils.trim(status));
        final String articleKeyword = StringUtils.trim(articleId);
        final String sortKey = StringUtils.defaultIfBlank(StringUtils.lowerCase(StringUtils.trim(sort)), "id_desc");

        final List<JSONObject> filtered = new ArrayList<>();
        for (final JSONObject image : getAll()) {
            if ("local".equals(bedFilter) && StringUtils.isBlank(image.optString(ImageInfo.LOCAL_URL))) {
                continue;
            }
            if ("ld246".equals(bedFilter) && StringUtils.isBlank(image.optString(ImageInfo.CLOUD_URLS))) {
                continue;
            }
            final boolean used = image.optBoolean(ImageInfo.USED, false);
            if ("used".equals(statusFilter) && !used) {
                continue;
            }
            if ("unused".equals(statusFilter) && used) {
                continue;
            }
            if (StringUtils.isNotBlank(articleKeyword) &&
                    !StringUtils.containsIgnoreCase(image.optString(ImageInfo.ARTICLE_ID), articleKeyword)) {
                continue;
            }
            filtered.add(image);
        }

        filtered.sort(new Comparator<JSONObject>() {
            @Override
            public int compare(final JSONObject a, final JSONObject b) {
                if ("id_asc".equals(sortKey)) {
                    return Integer.compare(a.optInt(ImageInfo.ID), b.optInt(ImageInfo.ID));
                }
                if ("uploadtime_asc".equals(sortKey) || "uploadtime_desc".equals(sortKey)) {
                    final int c = Long.compare(a.optLong(ImageInfo.UPLOAD_TIME), b.optLong(ImageInfo.UPLOAD_TIME));
                    if (0 != c) {
                        return "uploadtime_asc".equals(sortKey) ? c : -c;
                    }
                    return Integer.compare(b.optInt(ImageInfo.ID), a.optInt(ImageInfo.ID));
                }
                return Integer.compare(b.optInt(ImageInfo.ID), a.optInt(ImageInfo.ID));
            }
        });

        final long total = filtered.size();
        final int pageCount = (int) Math.max(1L, (total + pageSize - 1) / pageSize);
        final int page = Math.max(1, Math.min(requestedPage, pageCount));
        final JSONArray images = new JSONArray();
        final int from = (page - 1) * pageSize;
        final int to = Math.min(filtered.size(), from + pageSize);
        for (int i = from; i < to; i++) {
            images.put(filtered.get(i));
        }

        return new JSONObject()
                .put("images", images)
                .put("page", page)
                .put("pageSize", pageSize)
                .put("total", total)
                .put("pageCount", pageCount);
    }

    /**
     * Gets one image info record by its internal oId.
     *
     * @param oId the specified oId
     * @return image info, or {@code null}
     */
    public JSONObject getByOId(final String oId) {
        try {
            return imageInfoRepository.get(oId);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Gets image info failed [oId=" + oId + "]", e);
            return null;
        }
    }

    /**
     * Records a locally uploaded image if it has not been recorded yet.
     *
     * @param localURL the specified local image URL
     */
    public void recordLocalUpload(final String localURL) {
        if (StringUtils.isBlank(localURL)) {
            return;
        }
        try {
            final List<JSONObject> all = getAll();
            for (final JSONObject image : all) {
                if (StringUtils.equals(localURL, image.optString(ImageInfo.LOCAL_URL))) {
                    return;
                }
            }
            final JSONObject image = new JSONObject();
            image.put(Keys.OBJECT_ID, Ids.genTimeMillisId());
            image.put(ImageInfo.LOCAL_URL, localURL);
            image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
            image.put(ImageInfo.USED, false);
            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                imageInfoRepository.add(image);
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Records local image failed [url=" + localURL + "]", e);
        }
    }

    /**
     * Records a cloud uploaded image if it has not been recorded yet.
     *
     * @param label    the image bed label
     * @param cloudURL the specified cloud image URL
     */
    public void recordCloudUpload(final String label, final String cloudURL) {
        if (StringUtils.isBlank(cloudURL)) {
            return;
        }
        try {
            final List<JSONObject> all = getAll();
            for (final JSONObject image : all) {
                for (final String[] entry : parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS))) {
                    if (StringUtils.equals(cloudURL, entry[1])) {
                        return;
                    }
                }
            }
            final JSONObject image = new JSONObject();
            image.put(Keys.OBJECT_ID, Ids.genTimeMillisId());
            image.put(ImageInfo.CLOUD_URLS, appendCloudEntry("", label, cloudURL));
            image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
            image.put(ImageInfo.USED, false);
            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                imageInfoRepository.add(image);
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Records cloud image failed [url=" + cloudURL + "]", e);
        }
    }

    /**
     * Uploads the specified files to the image bed selected in image bed settings.
     *
     * @param files       the specified uploaded files
     * @param currentUser the specified current user
     * @return upload result JSON
     */
    public JSONObject uploadImages(final List<FileUpload> files, final JSONObject currentUser) {
        final JSONObject ret = new JSONObject();
        if (null == files || files.isEmpty()) {
            return ret.put("succ", false).put("msg", "请选择图片文件");
        }
        final String imageBed = Solos.getImageBed();
        final JSONArray urls = new JSONArray();
        final JSONArray errors = new JSONArray();
        int uploaded = 0;
        int failed = 0;
        for (final FileUpload file : files) {
            final String originalName = Solos.sanitizeFilename(null == file.getFilename() ? "image" : file.getFilename());
            try {
                final byte[] data = file.getData();
                if (null == data || 0 == data.length) {
                    throw new IllegalArgumentException("文件内容为空");
                }
                if (!IMAGE_EXT_PATTERN.matcher(originalName).find()) {
                    throw new IllegalArgumentException("不支持的图片格式");
                }
                final String url;
                if ("ld246".equalsIgnoreCase(imageBed)) {
                    final String[] entry = uploadBytesToLd246(data, originalName, currentUser);
                    url = entry[1];
                    recordCloudUpload(entry[0], url);
                } else {
                    url = LocalUploadProcessor.saveLocalImage(data, originalName);
                    recordLocalUpload(url);
                }
                urls.put(url);
                uploaded++;
            } catch (final Exception e) {
                failed++;
                final String msg = StringUtils.isNotBlank(e.getMessage()) ? e.getMessage() : "上传失败";
                errors.put(originalName + ": " + msg);
                LOGGER.log(Level.WARN, "Uploads image failed [name=" + originalName + "]", e);
            }
        }
        ret.put("succ", uploaded > 0);
        ret.put("imageBed", imageBed);
        ret.put("uploaded", uploaded);
        ret.put("failed", failed);
        ret.put("urls", urls);
        ret.put("errors", errors);
        if (0 == uploaded) {
            ret.put("msg", errors.length() > 0 ? errors.optString(0) : "上传失败");
        }
        return ret;
    }

    /**
     * Syncs image URLs found in the saved article with image info records.
     * <p>
     * Called after an article is added or updated; never breaks article saving on failure.
     * </p>
     *
     * @param articleId the specified article ID
     * @param content   the specified article content
     */
    public void syncArticleImages(final String articleId, final String content) {
        if (StringUtils.isBlank(articleId)) {
            return;
        }
        try {
            final Set<String> urls = extractImageURLs(content);
            final List<JSONObject> all = getAll();
            final List<JSONObject> toUpdate = new ArrayList<>();
            final List<JSONObject> toAdd = new ArrayList<>();
            final Set<String> covered = new HashSet<>();
            final Map<String, String> matchedByOId = new LinkedHashMap<>();
            final Set<String> ownerOIds = new HashSet<>();
            for (final String url : urls) {
                final List<JSONObject> candidates = new ArrayList<>();
                for (final JSONObject image : all) {
                    if (candidateURLs(image).contains(url)) {
                        candidates.add(image);
                    }
                }
                if (candidates.isEmpty()) {
                    continue;
                }
                final JSONObject owner = chooseOwner(candidates, url, Collections.singleton(articleId));
                final String ownerOId = owner.optString(Keys.OBJECT_ID);
                if (!matchedByOId.containsKey(ownerOId)) {
                    matchedByOId.put(ownerOId, url);
                }
                covered.add(url);
                ownerOIds.add(ownerOId);
            }

            for (final JSONObject image : all) {
                final String oId = image.optString(Keys.OBJECT_ID);
                if (ownerOIds.contains(oId)) {
                    final Set<String> articleIds = parseArticleIds(image.optString(ImageInfo.ARTICLE_ID));
                    articleIds.add(articleId);
                    image.put(ImageInfo.ARTICLE_ID, joinArticleIds(articleIds));
                    image.put(ImageInfo.USED_URL, matchedByOId.get(oId));
                    image.put(ImageInfo.USED, true);
                    toUpdate.add(image);
                } else {
                    final Set<String> articleIds = parseArticleIds(image.optString(ImageInfo.ARTICLE_ID));
                    if (articleIds.remove(articleId)) {
                        if (articleIds.isEmpty()) {
                            image.put(ImageInfo.ARTICLE_ID, "");
                            image.put(ImageInfo.USED_URL, "");
                            image.put(ImageInfo.USED, false);
                        } else {
                            image.put(ImageInfo.ARTICLE_ID, joinArticleIds(articleIds));
                        }
                        toUpdate.add(image);
                    }
                }
            }

            final long now = System.currentTimeMillis();
            for (final String url : urls) {
                if (covered.contains(url)) {
                    continue;
                }
                final JSONObject image = new JSONObject();
                image.put(Keys.OBJECT_ID, Ids.genTimeMillisId());
                image.put(ImageInfo.ARTICLE_ID, articleId);
                image.put(ImageInfo.USED_URL, url);
                image.put(ImageInfo.UPLOAD_TIME, now);
                image.put(ImageInfo.USED, true);
                if (LocalUploadProcessor.isLocalImageURL(url)) {
                    image.put(ImageInfo.LOCAL_URL, url);
                } else {
                    image.put(ImageInfo.CLOUD_URLS, CLOUD_LABEL_LD246 + "|" + url);
                }
                toAdd.add(image);
            }

            if (toUpdate.isEmpty() && toAdd.isEmpty()) {
                return;
            }
            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                for (final JSONObject image : toUpdate) {
                    imageInfoRepository.update(image.optString(Keys.OBJECT_ID), image);
                }
                for (final JSONObject image : toAdd) {
                    imageInfoRepository.add(image);
                }
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Syncs article images failed [articleId=" + articleId + "]", e);
        }
    }

    /**
     * Migrates images referenced by existing articles into image info records.
     * <p>
     * Used by upgrade scripts so that legacy articles written before 4.6.0 also show up in image management.
     * Idempotent: existing records are reused and only missing ones are added.
     * </p>
     *
     * @return summary JSON
     */
    public JSONObject migrateLegacyImages() {
        final JSONObject ret = new JSONObject();
        try {
            final JSONObject articlesResult = articleRepository.get(new Query().setPage(1, 100000));
            final List<JSONObject> articles = results(articlesResult);
            final int before = getAll().size();
            int migratedArticles = 0;
            final Map<String, String> contents = new LinkedHashMap<>();
            for (final JSONObject article : articles) {
                final String articleId = article.optString(Keys.OBJECT_ID);
                if (StringUtils.isBlank(articleId)) {
                    continue;
                }
                final String content = article.optString(Article.ARTICLE_CONTENT);
                contents.put(articleId, content);
                if (StringUtils.isBlank(content) || extractImageURLs(content).isEmpty()) {
                    continue;
                }
                syncArticleImages(articleId, content);
                migratedArticles++;
            }

            final List<JSONObject> all = getAll();
            final Set<String> toUpdate = applyActualUsageAll(all, contents);
            if (!toUpdate.isEmpty()) {
                final Transaction transaction = imageInfoRepository.beginTransaction();
                try {
                    for (final JSONObject image : all) {
                        if (toUpdate.contains(image.optString(Keys.OBJECT_ID))) {
                            imageInfoRepository.update(image.optString(Keys.OBJECT_ID), image);
                        }
                    }
                    transaction.commit();
                } catch (final Exception e) {
                    if (transaction.isActive()) {
                        transaction.rollback();
                    }
                    throw e;
                }
            }

            final int after = all.size();
            ret.put("succ", true);
            ret.put("articles", migratedArticles);
            ret.put("added", after - before);
            ret.put("total", after);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Migrates legacy article images failed", e);
            ret.put("succ", false);
            ret.put("msg", "迁移旧文章图片失败：" + e.getMessage());
        }
        return ret;
    }

    /**
     * Checks every stored image against all articles and updates its usage status.
     *
     * @return summary JSON
     */
    public JSONObject checkUsage() {
        final JSONObject ret = new JSONObject();
        try {
            final JSONObject articlesResult = articleRepository.get(new Query().setPage(1, 100000));
            final List<JSONObject> articles = results(articlesResult);
            final Map<String, String> contents = new LinkedHashMap<>();
            int articleCount = 0;
            for (final JSONObject article : articles) {
                final String articleId = article.optString(Keys.OBJECT_ID);
                final String content = article.optString(Article.ARTICLE_CONTENT);
                if (StringUtils.isBlank(articleId)) {
                    continue;
                }
                if (StringUtils.isNotBlank(content)) {
                    articleCount++;
                }
                contents.put(articleId, content);
            }

            final List<JSONObject> all = getAll();
            final Set<String> toUpdate = applyActualUsageAll(all, contents);
            int usedCnt = 0;
            for (final JSONObject image : all) {
                if (image.optBoolean(ImageInfo.USED, false)) {
                    usedCnt++;
                }
            }

            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                for (final JSONObject image : all) {
                    if (toUpdate.contains(image.optString(Keys.OBJECT_ID))) {
                        imageInfoRepository.update(image.optString(Keys.OBJECT_ID), image);
                    }
                }
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }

            ret.put("articles", articleCount);
            ret.put("total", all.size());
            ret.put("used", usedCnt);
            ret.put("unused", all.size() - usedCnt);
            ret.put("succ", true);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Checks image usage failed", e);
            ret.put("succ", false);
            ret.put("msg", "检查图片使用情况失败：" + e.getMessage());
        }
        return ret;
    }

    /**
     * Uploads the local image of a single record to the LianDi image bed.
     *
     * @param oId         the specified record oId
     * @param currentUser the specified current user
     * @return result JSON
     */
    public JSONObject uploadToCloud(final String oId, final JSONObject currentUser) {
        final JSONObject ret = new JSONObject();
        final JSONObject image = getByOId(oId);
        if (null == image) {
            return fail("图片记录不存在");
        }
        final String localURL = image.optString(ImageInfo.LOCAL_URL);
        if (StringUtils.isBlank(localURL) || StringUtils.isNotBlank(image.optString(ImageInfo.CLOUD_URLS))) {
            return fail("仅本地图床的图片可以上传到云图床");
        }
        try {
            final Path file = LocalUploadProcessor.resolveLocalURL(localURL);
            if (null == file) {
                return fail("本地图片文件不存在：" + localURL);
            }
            final String[] uploaded = uploadBytesToLd246(Files.readAllBytes(file), file.getFileName().toString(), currentUser);
            image.put(ImageInfo.CLOUD_URLS, appendCloudEntry(image.optString(ImageInfo.CLOUD_URLS), uploaded[0], uploaded[1]));
            if (StringUtils.isBlank(image.optString(ImageInfo.UPLOAD_TIME))) {
                image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
            }
            updateImage(image);
            ret.put("succ", true);
            ret.put("cloudURL", uploaded[1]);
            return ret;
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Uploads image to cloud failed [oId=" + oId + "]", e);
            return fail("上传到链滴图床失败：" + e.getMessage());
        }
    }

    /**
     * Downloads the cloud image of a single record to the local image bed.
     *
     * @param oId the specified record oId
     * @return result JSON
     */
    public JSONObject downloadToLocal(final String oId) {
        final JSONObject ret = new JSONObject();
        final JSONObject image = getByOId(oId);
        if (null == image) {
            return fail("图片记录不存在");
        }
        final List<String[]> entries = parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS));
        if (entries.isEmpty() || StringUtils.isNotBlank(image.optString(ImageInfo.LOCAL_URL))) {
            return fail("仅云图床的图片可以下载到本地图床");
        }
        try {
            final String localURL = downloadCloudToLocal(entries.get(0)[1]);
            image.put(ImageInfo.LOCAL_URL, localURL);
            if (StringUtils.isBlank(image.optString(ImageInfo.UPLOAD_TIME))) {
                image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
            }
            updateImage(image);
            ret.put("succ", true);
            ret.put("localURL", localURL);
            return ret;
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Downloads image to local failed [oId=" + oId + "]", e);
            return fail("下载到本地图床失败：" + e.getMessage());
        }
    }

    /**
     * Deletes an image record (only when it is not associated with any article).
     *
     * @param oId the specified record oId
     * @return result JSON
     */
    public JSONObject deleteImage(final String oId) {
        final JSONObject image = getByOId(oId);
        if (null == image) {
            return fail("图片记录不存在");
        }
        if (StringUtils.isNotBlank(image.optString(ImageInfo.ARTICLE_ID))) {
            return fail("该图片已关联文章，不能删除");
        }
        try {
            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                imageInfoRepository.remove(oId);
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
            // Remove the local file as well when no cloud copy exists.
            if (StringUtils.isBlank(image.optString(ImageInfo.CLOUD_URLS))) {
                final Path file = LocalUploadProcessor.resolveLocalURL(image.optString(ImageInfo.LOCAL_URL));
                if (null != file) {
                    Files.deleteIfExists(file);
                }
            }
            return new JSONObject().put("succ", true);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Deletes image failed [oId=" + oId + "]", e);
            return fail("删除失败：" + e.getMessage());
        }
    }

    /**
     * Updates the remark of an image record.
     *
     * @param oId    the specified record oId
     * @param remark the specified remark
     * @return result JSON
     */
    public JSONObject updateRemark(final String oId, final String remark) {
        final JSONObject image = getByOId(oId);
        if (null == image) {
            return fail("图片记录不存在");
        }
        try {
            image.put(ImageInfo.REMARK, StringUtils.trim(remark));
            updateImage(image);
            return new JSONObject().put("succ", true);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Updates image remark failed [oId=" + oId + "]", e);
            return fail("保存备注失败：" + e.getMessage());
        }
    }

    /**
     * Switches all article-associated images and article links to the target image bed.
     *
     * @param target      "local" or "ld246"
     * @param currentUser the specified current user
     * @return result JSON with processed/skipped/failed counts
     */
    public JSONObject switchAll(final String target, final JSONObject currentUser) {
        if (!"local".equals(target) && !"ld246".equals(target)) {
            return fail("未知的目标图床");
        }
        final JSONObject ret = new JSONObject();
        int processed = 0;
        int skipped = 0;
        int failed = 0;
        final JSONArray errors = new JSONArray();

        try {
            final Map<String, JSONObject> articles = loadArticles();
            final Map<String, String> contents = loadContents(articles);
            final List<JSONObject> all = getAll();
            final Map<String, Set<String>> urlArticles = urlArticlesMap(contents);
            final Map<String, JSONObject> urlOwner = resolveURLOwners(all, urlArticles);
            final Set<String> touchedOIds = new HashSet<>();
            for (final JSONObject image : all) {
                final Set<String> articleIds = usedArticles(image, urlOwner, urlArticles);
                if (articleIds.isEmpty()) {
                    skipped++;
                    continue;
                }
                try {
                    final String targetURL = ensureTargetURL(image, target, currentUser);
                    final Map<String, String> replacements = new LinkedHashMap<>();
                    for (final String candidate : candidateURLs(image)) {
                        if (!StringUtils.equals(candidate, targetURL)) {
                            replacements.put(candidate, targetURL);
                        }
                    }
                    boolean replaced = false;
                    for (final String articleId : articleIds) {
                        final String content = contents.get(articleId);
                        if (null == content) {
                            continue;
                        }
                        final String updated = replaceURLs(content, replacements);
                        if (!StringUtils.equals(content, updated)) {
                            contents.put(articleId, updated);
                            replaced = true;
                        }
                    }
                    if (replaced) {
                        image.put(ImageInfo.USED_URL, targetURL);
                    }
                    touchedOIds.add(image.optString(Keys.OBJECT_ID));
                    processed++;
                } catch (final Exception e) {
                    failed++;
                    LOGGER.log(Level.ERROR, "Switches image failed [oId=" + image.optString(Keys.OBJECT_ID) + "]", e);
                    errors.put("#" + image.optInt(ImageInfo.ID) + ": " + e.getMessage());
                }
            }

            final Set<String> changedOIds = applyActualUsageAll(all, contents);
            changedOIds.addAll(touchedOIds);

            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                for (final Map.Entry<String, String> entry : contents.entrySet()) {
                    final JSONObject article = articles.get(entry.getKey());
                    if (null == article) {
                        continue;
                    }
                    if (!StringUtils.equals(article.optString(Article.ARTICLE_CONTENT), entry.getValue())) {
                        article.put(Article.ARTICLE_CONTENT, entry.getValue());
                        articleRepository.update(entry.getKey(), article);
                    }
                }
                for (final JSONObject image : all) {
                    final String imageOId = image.optString(Keys.OBJECT_ID);
                    if (changedOIds.contains(imageOId)) {
                        imageInfoRepository.update(imageOId, image);
                    }
                }
                final JSONObject option = new JSONObject();
                option.put(Keys.OBJECT_ID, Option.ID_C_IMAGE_BED);
                option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_PREFERENCE);
                option.put(Option.OPTION_VALUE, target);
                optionMgmtService.addOrUpdateOption(option);
                transaction.commit();
                Statics.clear();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Switches all images failed", e);
            return fail("切换失败：" + e.getMessage());
        }

        ret.put("succ", true);
        ret.put("processed", processed);
        ret.put("skipped", skipped);
        ret.put("failed", failed);
        ret.put("errors", errors);
        ret.put("target", target);
        return ret;
    }

    /**
     * Switches a single image, or all images actually used by the articles which use this image,
     * to the target image bed.
     * <p>
     * The related articles are resolved from the actual article contents rather than the stored
     * {@code articleId} field, so stale associations never leak the switch into unrelated articles.
     * </p>
     *
     * @param oId         the specified image info record oId
     * @param target      "local" or "ld246"
     * @param scope       "single" or "article"
     * @param currentUser the specified current user
     * @return result JSON
     */
    public JSONObject switchImages(final String oId, final String target, final String scope, final JSONObject currentUser) {
        if (!"local".equals(target) && !"ld246".equals(target)) {
            return fail("未知的目标图床");
        }
        final boolean articleScope = "article".equals(scope);
        if (!articleScope && !"single".equals(scope)) {
            return fail("未知的切换范围");
        }
        final JSONObject targetImage = getByOId(oId);
        if (null == targetImage) {
            return fail("图片记录不存在");
        }

        final JSONObject ret = new JSONObject();
        int processed = 0;
        int failed = 0;
        final JSONArray errors = new JSONArray();

        try {
            final Map<String, JSONObject> articles = loadArticles();
            final Map<String, String> contents = loadContents(articles);
            final List<JSONObject> all = getAll();
            final Map<String, Set<String>> urlArticles = urlArticlesMap(contents);
            final Map<String, JSONObject> urlOwner = resolveURLOwners(all, urlArticles);

            JSONObject targetInAll = targetImage;
            for (final JSONObject image : all) {
                if (StringUtils.equals(oId, image.optString(Keys.OBJECT_ID))) {
                    targetInAll = image;
                    break;
                }
            }

            // 以文章正文为准，找到当前图片实际关联的文章
            final Set<String> scopeArticleIds = usedArticles(targetInAll, urlOwner, urlArticles);
            if (articleScope && scopeArticleIds.isEmpty()) {
                return fail("该图片未关联文章，无法切换关联文章涉及到的图片");
            }

            final List<JSONObject> selected = new ArrayList<>();
            if (articleScope) {
                for (final JSONObject image : all) {
                    if (!Collections.disjoint(usedArticles(image, urlOwner, urlArticles), scopeArticleIds)) {
                        selected.add(image);
                    }
                }
            } else {
                selected.add(targetInAll);
            }

            final Set<String> touchedOIds = new HashSet<>();
            for (final JSONObject image : selected) {
                try {
                    final Set<String> articleIds = usedArticles(image, urlOwner, urlArticles);
                    final String targetURL = ensureTargetURL(image, target, currentUser);
                    final Map<String, String> replacements = new LinkedHashMap<>();
                    for (final String candidate : candidateURLs(image)) {
                        if (!StringUtils.equals(candidate, targetURL)) {
                            replacements.put(candidate, targetURL);
                        }
                    }
                    boolean replaced = false;
                    for (final String articleId : articleIds) {
                        final String content = contents.get(articleId);
                        if (null == content) {
                            continue;
                        }
                        final String updated = replaceURLs(content, replacements);
                        if (!StringUtils.equals(content, updated)) {
                            contents.put(articleId, updated);
                            replaced = true;
                        }
                    }
                    if (replaced) {
                        image.put(ImageInfo.USED_URL, targetURL);
                    }
                    touchedOIds.add(image.optString(Keys.OBJECT_ID));
                    processed++;
                } catch (final Exception e) {
                    failed++;
                    LOGGER.log(Level.ERROR, "Switches image failed [oId=" + image.optString(Keys.OBJECT_ID) + "]", e);
                    errors.put("#" + image.optInt(ImageInfo.ID) + ": " + e.getMessage());
                }
            }

            final Set<String> changedOIds = applyActualUsageAll(all, contents);
            changedOIds.addAll(touchedOIds);

            if (!changedOIds.isEmpty()) {
                final Transaction transaction = imageInfoRepository.beginTransaction();
                try {
                    boolean articleUpdated = false;
                    for (final Map.Entry<String, String> entry : contents.entrySet()) {
                        final JSONObject article = articles.get(entry.getKey());
                        if (null == article) {
                            continue;
                        }
                        if (!StringUtils.equals(article.optString(Article.ARTICLE_CONTENT), entry.getValue())) {
                            article.put(Article.ARTICLE_CONTENT, entry.getValue());
                            articleRepository.update(entry.getKey(), article);
                            articleUpdated = true;
                        }
                    }
                    for (final JSONObject image : all) {
                        final String imageOId = image.optString(Keys.OBJECT_ID);
                        if (changedOIds.contains(imageOId)) {
                            imageInfoRepository.update(imageOId, image);
                        }
                    }
                    transaction.commit();
                    if (articleUpdated) {
                        Statics.clear();
                    }
                } catch (final Exception e) {
                    if (transaction.isActive()) {
                        transaction.rollback();
                    }
                    throw e;
                }
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Switches images failed [oId=" + oId + "]", e);
            return fail("切换失败：" + e.getMessage());
        }

        ret.put("succ", true);
        ret.put("processed", processed);
        ret.put("failed", failed);
        ret.put("errors", errors);
        ret.put("target", target);
        ret.put("scope", scope);
        return ret;
    }

    /**
     * Removes the association of the specified deleted article from all image records.
     *
     * @param articleId the specified article ID
     */
    public void detachArticle(final String articleId) {
        if (StringUtils.isBlank(articleId)) {
            return;
        }
        try {
            final List<JSONObject> all = getAll();
            final List<JSONObject> updates = new ArrayList<>();
            for (final JSONObject image : all) {
                final Set<String> articleIds = parseArticleIds(image.optString(ImageInfo.ARTICLE_ID));
                if (!articleIds.remove(articleId)) {
                    continue;
                }
                image.put(ImageInfo.ARTICLE_ID, joinArticleIds(articleIds));
                if (articleIds.isEmpty()) {
                    image.put(ImageInfo.USED_URL, "");
                    image.put(ImageInfo.USED, false);
                }
                updates.add(image);
            }
            if (updates.isEmpty()) {
                return;
            }
            final Transaction transaction = imageInfoRepository.beginTransaction();
            try {
                for (final JSONObject image : updates) {
                    imageInfoRepository.update(image.optString(Keys.OBJECT_ID), image);
                }
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Detaches article images failed [articleId=" + articleId + "]", e);
        }
    }

    private String ensureTargetURL(final JSONObject image, final String target, final JSONObject currentUser) throws Exception {
        if ("local".equals(target)) {
            if (StringUtils.isBlank(image.optString(ImageInfo.LOCAL_URL))) {
                final List<String[]> entries = parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS));
                if (entries.isEmpty()) {
                    throw new IllegalStateException("本地和云图床地址均为空");
                }
                final String localURL = downloadCloudToLocal(entries.get(0)[1]);
                image.put(ImageInfo.LOCAL_URL, localURL);
                if (StringUtils.isBlank(image.optString(ImageInfo.UPLOAD_TIME))) {
                    image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
                }
            }
            return image.optString(ImageInfo.LOCAL_URL);
        }

        final List<String[]> entries = parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS));
        final String usedURL = image.optString(ImageInfo.USED_URL);
        if (!entries.isEmpty()) {
            for (final String[] entry : entries) {
                if (StringUtils.equals(usedURL, entry[1])) {
                    return entry[1];
                }
            }
            return entries.get(0)[1];
        }
        final String localURL = image.optString(ImageInfo.LOCAL_URL);
        if (StringUtils.isBlank(localURL)) {
            throw new IllegalStateException("本地和云图床地址均为空");
        }
        final Path file = LocalUploadProcessor.resolveLocalURL(localURL);
        if (null == file) {
            throw new IllegalStateException("本地图片文件不存在：" + localURL);
        }
        final String[] uploaded = uploadBytesToLd246(Files.readAllBytes(file), file.getFileName().toString(), currentUser);
        image.put(ImageInfo.CLOUD_URLS, appendCloudEntry(image.optString(ImageInfo.CLOUD_URLS), uploaded[0], uploaded[1]));
        if (StringUtils.isBlank(image.optString(ImageInfo.UPLOAD_TIME))) {
            image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
        }
        return uploaded[1];
    }

    private Map<String, JSONObject> loadArticles() throws RepositoryException {
        final Map<String, JSONObject> ret = new LinkedHashMap<>();
        for (final JSONObject article : results(articleRepository.get(new Query().setPage(1, 100000)))) {
            ret.put(article.optString(Keys.OBJECT_ID), article);
        }
        return ret;
    }

    @SuppressWarnings("unchecked")
    private static List<JSONObject> results(final JSONObject queryResult) {
        final Object raw = null == queryResult ? null : queryResult.opt(Keys.RESULTS);
        return raw instanceof List ? (List<JSONObject>) raw : Collections.emptyList();
    }

    private static String replaceURLs(final String content, final Map<String, String> replacements) {
        String ret = content;
        final List<String> sources = new ArrayList<>(replacements.keySet());
        sources.sort(Comparator.comparingInt(String::length).reversed());
        for (final String source : sources) {
            if (StringUtils.isNotBlank(source)) {
                ret = StringUtils.replace(ret, source, replacements.get(source));
            }
        }
        return ret;
    }

    private void updateImage(final JSONObject image) throws RepositoryException {
        final Transaction transaction = imageInfoRepository.beginTransaction();
        try {
            imageInfoRepository.update(image.optString(Keys.OBJECT_ID), image);
            transaction.commit();
        } catch (final Exception e) {
            if (transaction.isActive()) {
                transaction.rollback();
            }
            throw e;
        }
    }

    private String downloadCloudToLocal(final String cloudURL) throws Exception {
        final HttpResponse res = HttpRequest.get(cloudURL).header("User-Agent", Solos.USER_AGENT).
                connectionTimeout(5000).timeout(15000).send();
        try {
            if (200 != res.statusCode()) {
                throw new IllegalStateException("下载返回状态码 " + res.statusCode());
            }
            final byte[] bytes = res.bodyBytes();
            String filename = cloudLabel(cloudURL);
            if (StringUtils.isBlank(StringUtils.substringAfterLast(filename, "."))) {
                filename = filename + ".png";
            }
            return LocalUploadProcessor.saveLocalImage(bytes, filename);
        } finally {
            res.close();
        }
    }

    private String[] uploadBytesToLd246(final byte[] data, final String filename, final JSONObject currentUser) throws Exception {
        if (null == currentUser) {
            throw new IllegalStateException("请先登录后台");
        }
        final JSONObject token = Solos.getLd246UploadToken(
                currentUser.optString(User.USER_NAME), currentUser.optString(UserExt.USER_B3_KEY));
        if (null == token) {
            throw new IllegalStateException(StringUtils.isNotBlank(Solos.getUploadMsg()) ?
                    Solos.getUploadMsg() : "获取链滴上传令牌失败，请检查图床设置中的 B3 Key");
        }
        final String ext = StringUtils.defaultIfBlank(StringUtils.substringAfterLast(filename, "."), "png");
        final Path tmp = Files.createTempFile("solo-image-", "." + ext);
        try {
            Files.write(tmp, data);
            final HttpResponse res = HttpRequest.post(token.optString(Common.UPLOAD_URL)).
                    header("User-Agent", Solos.USER_AGENT).
                    header("X-Upload-Token", token.optString(Common.UPLOAD_TOKEN)).
                    connectionTimeout(5000).timeout(15000).form("file[]", tmp.toFile()).send();
            try {
                res.charset("UTF-8");
                if (200 != res.statusCode()) {
                    throw new IllegalStateException("链滴上传返回状态码 " + res.statusCode());
                }
                final JSONObject body = new JSONObject(res.bodyText());
                if (0 != body.optInt(Keys.CODE)) {
                    throw new IllegalStateException(body.optString(Keys.MSG, "链滴上传失败"));
                }
                final JSONObject succMap = body.optJSONObject(Common.DATA).optJSONObject("succMap");
                if (null == succMap || 0 == succMap.length()) {
                    throw new IllegalStateException("链滴上传未返回图片地址");
                }
                final String label = succMap.keys().next();
                return new String[]{CLOUD_LABEL_LD246, succMap.optString(label)};
            } finally {
                res.close();
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static Set<String> extractImageURLs(final String content) {
        final Set<String> ret = new LinkedHashSet<>();
        if (StringUtils.isBlank(content)) {
            return ret;
        }
        final Matcher matcher = URL_PATTERN.matcher(content);
        while (matcher.find()) {
            String url = matcher.group();
            while (StringUtils.endsWithAny(url, ",", ";", "。", "，", "\\", "!", "~")) {
                url = StringUtils.removeEnd(url, url.substring(url.length() - 1));
            }
            if (IMAGE_EXT_PATTERN.matcher(url).find()) {
                ret.add(url);
            }
        }
        return ret;
    }

    private static List<String> candidateURLs(final JSONObject image) {
        final Set<String> ret = new LinkedHashSet<>();
        addIfNotBlank(ret, image.optString(ImageInfo.LOCAL_URL));
        for (final String[] entry : parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS))) {
            addIfNotBlank(ret, entry[1]);
        }
        addIfNotBlank(ret, image.optString(ImageInfo.USED_URL));
        return new ArrayList<>(ret);
    }

    private static void addIfNotBlank(final Set<String> set, final String value) {
        if (StringUtils.isNotBlank(value)) {
            set.add(value);
        }
    }

    private static List<String[]> parseCloudEntries(final String cloudURLs) {
        final List<String[]> ret = new ArrayList<>();
        if (StringUtils.isBlank(cloudURLs)) {
            return ret;
        }
        for (final String line : StringUtils.split(cloudURLs, "\r\n")) {
            final String trimmed = StringUtils.trim(line);
            if (StringUtils.isBlank(trimmed)) {
                continue;
            }
            final String url = StringUtils.trim(StringUtils.substringAfterLast(trimmed, "|"));
            if (StringUtils.isBlank(url)) {
                continue;
            }
            String label = StringUtils.trim(StringUtils.substringBeforeLast(trimmed, "|"));
            if (StringUtils.isBlank(label) || IMAGE_EXT_PATTERN.matcher(label).matches()) {
                label = CLOUD_LABEL_LD246;
            }
            ret.add(new String[]{label, url});
        }
        return ret;
    }

    private static String appendCloudEntry(final String existing, final String label, final String url) {
        final List<String[]> entries = parseCloudEntries(existing);
        boolean exists = false;
        for (final String[] entry : entries) {
            if (StringUtils.equals(entry[1], url)) {
                exists = true;
                break;
            }
        }
        final String normalizedLabel = StringUtils.isBlank(label) || IMAGE_EXT_PATTERN.matcher(label).matches() ?
                CLOUD_LABEL_LD246 : label;
        final StringBuilder sb = new StringBuilder();
        for (final String[] entry : entries) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(entry[0]).append("|").append(entry[1]);
        }
        if (!exists) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(normalizedLabel).append("|").append(url);
        }
        return sb.toString();
    }

    private static String cloudLabel(final String url) {
        String path = StringUtils.substringBefore(StringUtils.substringAfter(url, "://"), "?");
        if (StringUtils.isBlank(path)) {
            path = url;
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        name = name.replaceAll("[^a-zA-Z0-9._\\-]", "");
        return StringUtils.defaultIfBlank(name, "image");
    }

    /**
     * Builds a URL to article IDs index from the actual article contents.
     */
    private static Map<String, Set<String>> urlArticlesMap(final Map<String, String> contents) {
        final Map<String, Set<String>> ret = new HashMap<>();
        for (final Map.Entry<String, String> entry : contents.entrySet()) {
            for (final String url : extractImageURLs(entry.getValue())) {
                ret.computeIfAbsent(url, k -> new LinkedHashSet<>()).add(entry.getKey());
            }
        }
        return ret;
    }

    /**
     * Resolves the owner record of each URL. When several records share one URL (the same image
     * content uploaded and de-duplicated by the cloud image bed), the URL belongs to a single
     * record: the one whose usedURL already points to it, otherwise one already associated with
     * the using articles, otherwise the earliest record.
     */
    private static Map<String, JSONObject> resolveURLOwners(final List<JSONObject> all,
                                                            final Map<String, Set<String>> urlArticles) {
        final Map<String, List<JSONObject>> candidates = new LinkedHashMap<>();
        for (final JSONObject image : all) {
            for (final String url : candidateURLs(image)) {
                candidates.computeIfAbsent(url, k -> new ArrayList<>()).add(image);
            }
        }
        final Map<String, JSONObject> ret = new HashMap<>();
        for (final Map.Entry<String, List<JSONObject>> entry : candidates.entrySet()) {
            ret.put(entry.getKey(), chooseOwner(entry.getValue(), entry.getKey(), urlArticles.get(entry.getKey())));
        }
        return ret;
    }

    private static JSONObject chooseOwner(final List<JSONObject> candidates, final String url, final Set<String> articles) {
        JSONObject best = null;
        for (final JSONObject image : candidates) {
            if (StringUtils.equals(image.optString(ImageInfo.USED_URL), url) &&
                    (null == best || image.optInt(ImageInfo.ID) < best.optInt(ImageInfo.ID))) {
                best = image;
            }
        }
        if (null != best) {
            return best;
        }
        if (null != articles && !articles.isEmpty()) {
            for (final JSONObject image : candidates) {
                final Set<String> ids = parseArticleIds(image.optString(ImageInfo.ARTICLE_ID));
                if (!Collections.disjoint(ids, articles) &&
                        (null == best || image.optInt(ImageInfo.ID) < best.optInt(ImageInfo.ID))) {
                    best = image;
                }
            }
            if (null != best) {
                return best;
            }
        }
        for (final JSONObject image : candidates) {
            if (null == best || image.optInt(ImageInfo.ID) < best.optInt(ImageInfo.ID)) {
                best = image;
            }
        }
        return best;
    }

    /**
     * Gets IDs of the articles that actually use the specified image (only URLs owned by it count).
     */
    private static Set<String> usedArticles(final JSONObject image, final Map<String, JSONObject> urlOwner,
                                            final Map<String, Set<String>> urlArticles) {
        final Set<String> ret = new LinkedHashSet<>();
        for (final String candidate : candidateURLs(image)) {
            if (urlOwner.get(candidate) != image) {
                continue;
            }
            final Set<String> ids = urlArticles.get(candidate);
            if (null != ids) {
                ret.addAll(ids);
            }
        }
        return ret;
    }

    /**
     * Recomputes the association fields of all images from the actual article contents.
     *
     * @return oIds of the images whose association fields changed
     */
    private static Set<String> applyActualUsageAll(final List<JSONObject> all, final Map<String, String> contents) {
        final Map<String, Set<String>> urlArticles = urlArticlesMap(contents);
        final Map<String, JSONObject> urlOwner = resolveURLOwners(all, urlArticles);
        final Set<String> changed = new LinkedHashSet<>();
        for (final JSONObject image : all) {
            String matchedURL = null;
            final Set<String> articles = new LinkedHashSet<>();
            for (final String candidate : candidateURLs(image)) {
                if (urlOwner.get(candidate) != image) {
                    continue;
                }
                final Set<String> ids = urlArticles.get(candidate);
                if (null != ids && !ids.isEmpty()) {
                    if (null == matchedURL) {
                        matchedURL = candidate;
                    }
                    articles.addAll(ids);
                }
            }
            final String newArticleIds = articles.isEmpty() ? "" : joinArticleIds(articles);
            final String newUsedURL = null == matchedURL ? "" : matchedURL;
            final boolean newUsed = !articles.isEmpty();
            if (!StringUtils.equals(image.optString(ImageInfo.ARTICLE_ID), newArticleIds)
                    || !StringUtils.equals(image.optString(ImageInfo.USED_URL), newUsedURL)
                    || image.optBoolean(ImageInfo.USED, false) != newUsed) {
                image.put(ImageInfo.ARTICLE_ID, newArticleIds);
                image.put(ImageInfo.USED_URL, newUsedURL);
                image.put(ImageInfo.USED, newUsed);
                changed.add(image.optString(Keys.OBJECT_ID));
            }
        }
        return changed;
    }

    private static Map<String, String> loadContents(final Map<String, JSONObject> articles) {
        final Map<String, String> ret = new LinkedHashMap<>();
        for (final Map.Entry<String, JSONObject> entry : articles.entrySet()) {
            ret.put(entry.getKey(), entry.getValue().optString(Article.ARTICLE_CONTENT));
        }
        return ret;
    }

    private static Set<String> parseArticleIds(final String raw) {
        final Set<String> ret = new LinkedHashSet<>();
        if (StringUtils.isBlank(raw)) {
            return ret;
        }
        for (final String id : Arrays.asList(StringUtils.split(raw, ";"))) {
            if (StringUtils.isNotBlank(id)) {
                ret.add(StringUtils.trim(id));
            }
        }
        return ret;
    }

    private static String joinArticleIds(final Set<String> ids) {
        final List<String> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        return StringUtils.join(sorted, ";");
    }

    private static JSONObject fail(final String msg) {
        return new JSONObject().put("succ", false).put("msg", msg);
    }
}
