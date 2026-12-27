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
import org.b3log.solo.util.ImageFetcher;
import org.b3log.solo.util.Solos;
import org.b3log.solo.util.Statics;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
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
import java.util.function.Consumer;

/**
 * Image info management: records uploaded images, syncs article usage, uploads to cloud image bed,
 * downloads to local image bed, and switches article image links between beds.
 *
 * @author maxf
 * @since 4.6.0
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
     * Label of unmatched cloud image URLs.
     */
    private static final String CLOUD_LABEL_OTHER = "其他";

    /**
     * Default domain of the LianDi cloud image bed.
     */
    private static final String DEFAULT_CLOUD_DOMAIN = "b3logfile.com";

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
     * Option query service.
     */
    @Inject
    private OptionQueryService optionQueryService;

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
     * @param imageBed          the image bed type filter: local, ld246, other, cloud:&lt;label&gt; or empty for all
     * @param status            the usage status filter: used, unused, local_only, cloud_only or empty for all
     * @param articleId         the article ID keyword filter
     * @param sort              the sort key: id_desc, id_asc, uploadTime_desc, uploadTime_asc
     * @return query result with images, page, pageSize, total, pageCount and bedTypes
     */
    public JSONObject queryImages(final int requestedPage, final int requestedPageSize,
                                  final String imageBed, final String status, final String articleId, final String sort) {
        final int pageSize = Math.min(100, Math.max(1, requestedPageSize));
        final String bedFilter = StringUtils.lowerCase(StringUtils.trim(imageBed));
        final String statusFilter = StringUtils.lowerCase(StringUtils.trim(status));
        final String articleKeyword = StringUtils.trim(articleId);
        final String sortKey = StringUtils.defaultIfBlank(StringUtils.lowerCase(StringUtils.trim(sort)), "id_desc");

        final List<JSONObject> all = getAll();
        final List<JSONObject> filtered = new ArrayList<>();
        for (final JSONObject image : all) {
            final boolean hasLocal = StringUtils.isNotBlank(image.optString(ImageInfo.LOCAL_URL));
            final boolean hasCloud = !parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS)).isEmpty();
            if (StringUtils.isNotBlank(bedFilter) && !matchesBedFilter(image, bedFilter, hasLocal)) {
                continue;
            }
            final boolean used = image.optBoolean(ImageInfo.USED, false);
            if ("used".equals(statusFilter) && !used) {
                continue;
            }
            if ("unused".equals(statusFilter) && used) {
                continue;
            }
            if ("local_only".equals(statusFilter) && !(hasLocal && !hasCloud)) {
                continue;
            }
            if ("cloud_only".equals(statusFilter) && !(!hasLocal && hasCloud)) {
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
                .put("pageCount", pageCount)
                .put("bedTypes", collectBedTypes(all));
    }

    /**
     * Gets the saved image bed domain rules, falling back to the current site domain for the local
     * image bed and {@code b3logfile.com} for the LianDi image bed.
     *
     * @param defaultLocalDomain the default local domain
     * @return domain rules with local and ld246 arrays
     */
    public JSONObject getImageBedDomains(final String defaultLocalDomain) {
        final JSONObject ret = new JSONObject();
        try {
            final JSONObject saved = loadSavedImageBedDomains();
            if (null != saved) {
                final JSONArray local = normalizeDomains(saved.opt("local"));
                final JSONArray ld246 = normalizeDomains(saved.opt("ld246"));
                ret.put("local", local);
                ret.put("ld246", ld246);
                ret.put("configured", true);
            }
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Loads image bed domains failed", e);
        }
        JSONArray local = ret.optJSONArray("local");
        if (null == local || 0 == local.length()) {
            local = new JSONArray();
            final String defaultDomain = normalizeDomain(defaultLocalDomain);
            if (StringUtils.isNotBlank(defaultDomain)) {
                local.put(defaultDomain);
            }
            ret.put("local", local);
            ret.put("configured", false);
        }
        JSONArray ld246 = ret.optJSONArray("ld246");
        if (null == ld246 || 0 == ld246.length()) {
            ld246 = new JSONArray();
            ld246.put(DEFAULT_CLOUD_DOMAIN);
            ret.put("ld246", ld246);
        }
        return ret;
    }

    /**
     * Corrects the image bed classification of all image records according to domain rules.
     * <p>
     * URLs matching local domains are stored as {@code localURL}; URLs matching LianDi domains are
     * stored in {@code cloudURLs} with label "链滴"; all remaining URLs are stored in
     * {@code cloudURLs} with label "其他". The domain rules are saved for next time.
     * </p>
     *
     * @param domains            the specified domain rules, may be {@code null} to use saved/default rules
     * @param defaultLocalDomain the default local domain
     * @return result JSON with classification counts
     */
    public JSONObject fixImages(final JSONObject domains, final String defaultLocalDomain) {
        final JSONObject ret = new JSONObject();
        try {
            JSONObject effective = null == domains ? new JSONObject() : domains;
            JSONArray localDomains = normalizeDomains(effective.opt("local"));
            JSONArray cloudDomains = normalizeDomains(effective.opt("ld246"));
            if (localDomains.isEmpty() && cloudDomains.isEmpty()) {
                final JSONObject saved = getImageBedDomains(defaultLocalDomain);
                localDomains = saved.optJSONArray("local");
                cloudDomains = saved.optJSONArray("ld246");
            } else {
                if (localDomains.isEmpty()) {
                    final JSONObject saved = getImageBedDomains(defaultLocalDomain);
                    localDomains = saved.optJSONArray("local");
                }
                if (cloudDomains.isEmpty()) {
                    cloudDomains.put(DEFAULT_CLOUD_DOMAIN);
                }
            }
            final List<String> localDomainList = toStringList(localDomains);
            final List<String> cloudDomainList = toStringList(cloudDomains);

            final JSONObject domainsJSON = new JSONObject().put("local", localDomains).put("ld246", cloudDomains);
            saveImageBedDomains(domainsJSON);

            final List<JSONObject> all = getAll();
            final Map<String, JSONObject> articles = loadArticles();
            final Map<String, String> contents = loadContents(articles);
            final Set<String> changedOIds = new LinkedHashSet<>();
            int localCount = 0;
            int ld246Count = 0;
            int otherCount = 0;
            for (final JSONObject image : all) {
                final String oldLocal = image.optString(ImageInfo.LOCAL_URL, "");
                final String oldCloud = image.optString(ImageInfo.CLOUD_URLS, "");
                final Map<String, String> urlsByKey = new LinkedHashMap<>();
                addURLByKey(urlsByKey, image.optString(ImageInfo.USED_URL, ""));
                addURLByKey(urlsByKey, oldLocal);
                for (final String[] entry : parseCloudEntries(oldCloud)) {
                    addURLByKey(urlsByKey, entry[1]);
                }

                final List<String> localURLs = new ArrayList<>();
                final List<String> ld246URLs = new ArrayList<>();
                final List<String> otherURLs = new ArrayList<>();
                for (final String url : urlsByKey.values()) {
                    final String category = classifyImageURL(url, localDomainList, cloudDomainList);
                    if ("local".equals(category)) {
                        localURLs.add(url);
                        localCount++;
                    } else if ("ld246".equals(category)) {
                        ld246URLs.add(url);
                        ld246Count++;
                    } else {
                        otherURLs.add(url);
                        otherCount++;
                    }
                }

                final String newLocal = localURLs.isEmpty() ? "" : localURLs.get(0);
                final StringBuilder cloudBuilder = new StringBuilder();
                for (final String url : ld246URLs) {
                    appendCloudLine(cloudBuilder, CLOUD_LABEL_LD246, url);
                }
                for (final String url : otherURLs) {
                    appendCloudLine(cloudBuilder, CLOUD_LABEL_OTHER, url);
                }
                final String newCloud = cloudBuilder.toString();
                if (!StringUtils.equals(oldLocal, newLocal) || !StringUtils.equals(oldCloud, newCloud)) {
                    image.put(ImageInfo.LOCAL_URL, newLocal);
                    image.put(ImageInfo.CLOUD_URLS, newCloud);
                    changedOIds.add(image.optString(Keys.OBJECT_ID));
                }
            }

            final Set<String> usageChanged = applyActualUsageAll(all, contents);
            changedOIds.addAll(usageChanged);
            if (!changedOIds.isEmpty()) {
                final Transaction transaction = imageInfoRepository.beginTransaction();
                try {
                    for (final JSONObject image : all) {
                        final String oId = image.optString(Keys.OBJECT_ID);
                        if (changedOIds.contains(oId)) {
                            imageInfoRepository.update(oId, image);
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

            ret.put("succ", true);
            ret.put("total", all.size());
            ret.put("changed", changedOIds.size());
            ret.put("localURLs", localCount);
            ret.put("ld246URLs", ld246Count);
            ret.put("otherURLs", otherCount);
            ret.put("domains", domainsJSON);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Fixes image bed classification failed", e);
            ret.put("succ", false);
            ret.put("msg", "一键修正失败：" + e.getMessage());
        }
        return ret;
    }

    private static boolean matchesBedFilter(final JSONObject image, final String bedFilter, final boolean hasLocal) {
        if ("local".equals(bedFilter)) {
            return hasLocal;
        }
        if ("ld246".equals(bedFilter)) {
            return hasCloudLabel(image, CLOUD_LABEL_LD246);
        }
        if ("other".equals(bedFilter)) {
            return hasCloudLabel(image, CLOUD_LABEL_OTHER);
        }
        if (bedFilter.startsWith("cloud:")) {
            return hasCloudLabel(image, bedFilter.substring("cloud:".length()));
        }
        return hasCloudLabel(image, bedFilter);
    }

    private static boolean hasCloudLabel(final JSONObject image, final String label) {
        for (final String[] entry : parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS))) {
            if (StringUtils.equals(label, entry[0])) {
                return true;
            }
        }
        return false;
    }

    private static JSONArray collectBedTypes(final List<JSONObject> all) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (final JSONObject image : all) {
            if (StringUtils.isNotBlank(image.optString(ImageInfo.LOCAL_URL))) {
                counts.merge("local", 1, Integer::sum);
            }
            final Set<String> labels = new LinkedHashSet<>();
            for (final String[] entry : parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS))) {
                final String label = entry[0];
                final String value;
                if (StringUtils.equals(CLOUD_LABEL_LD246, label)) {
                    value = "ld246";
                } else if (StringUtils.equals(CLOUD_LABEL_OTHER, label)) {
                    value = "other";
                } else {
                    value = "cloud:" + label;
                }
                if (labels.add(value)) {
                    counts.merge(value, 1, Integer::sum);
                }
            }
        }
        final List<String> order = new ArrayList<>();
        if (counts.containsKey("local")) {
            order.add("local");
        }
        if (counts.containsKey("ld246")) {
            order.add("ld246");
        }
        if (counts.containsKey("other")) {
            order.add("other");
        }
        final List<String> custom = new ArrayList<>();
        for (final String key : counts.keySet()) {
            if (key.startsWith("cloud:")) {
                custom.add(key);
            }
        }
        Collections.sort(custom);
        order.addAll(custom);
        final JSONArray ret = new JSONArray();
        for (final String value : order) {
            ret.put(new JSONObject().put("value", value).put("count", counts.get(value)));
        }
        return ret;
    }

    private JSONObject loadSavedImageBedDomains() {
        try {
            final JSONObject option = optionQueryService.getOptionById(Option.ID_C_IMAGE_BED_DOMAINS);
            if (null == option) {
                return null;
            }
            final String raw = option.optString(Option.OPTION_VALUE, "");
            if (StringUtils.isBlank(raw)) {
                return null;
            }
            return new JSONObject(raw);
        } catch (final Exception e) {
            return null;
        }
    }

    private void saveImageBedDomains(final JSONObject domains) throws Exception {
        final JSONObject option = new JSONObject();
        option.put(Keys.OBJECT_ID, Option.ID_C_IMAGE_BED_DOMAINS);
        option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_PREFERENCE);
        option.put(Option.OPTION_VALUE, domains.toString());
        optionMgmtService.addOrUpdateOption(option);
    }

    private static JSONArray normalizeDomains(final Object raw) {
        final JSONArray ret = new JSONArray();
        if (null == raw) {
            return ret;
        }
        final Set<String> seen = new LinkedHashSet<>();
        if (raw instanceof JSONArray) {
            final JSONArray arr = (JSONArray) raw;
            for (int i = 0; i < arr.length(); i++) {
                addDomainTokens(seen, arr.optString(i, ""));
            }
        } else {
            addDomainTokens(seen, String.valueOf(raw));
        }
        for (final String domain : seen) {
            ret.put(domain);
        }
        return ret;
    }

    private static void addDomainTokens(final Set<String> target, final String raw) {
        if (StringUtils.isBlank(raw)) {
            return;
        }
        for (final String token : StringUtils.split(StringUtils.trim(raw), " ,;\t\r\n")) {
            final String domain = normalizeDomain(token);
            if (StringUtils.isNotBlank(domain)) {
                target.add(domain);
            }
        }
    }

    private static String normalizeDomain(final String raw) {
        if (StringUtils.isBlank(raw)) {
            return "";
        }
        String s = StringUtils.lowerCase(StringUtils.trim(raw));
        boolean wildcard = false;
        if (s.startsWith("*.")) {
            wildcard = true;
            s = s.substring(2);
        }
        final int schemeIdx = s.indexOf("://");
        if (schemeIdx >= 0) {
            s = s.substring(schemeIdx + 3);
        }
        if (s.startsWith("//")) {
            s = s.substring(2);
        }
        s = StringUtils.substringBefore(s, "/");
        s = StringUtils.substringBefore(s, "?");
        s = StringUtils.substringBefore(s, "#");
        final int atIdx = s.lastIndexOf('@');
        if (atIdx >= 0) {
            s = s.substring(atIdx + 1);
        }
        if (!s.startsWith("[")) {
            final int colonIdx = s.indexOf(':');
            if (colonIdx >= 0) {
                s = s.substring(0, colonIdx);
            }
        }
        s = StringUtils.removeEnd(s, ".");
        if (StringUtils.isBlank(s)) {
            return "";
        }
        return wildcard ? "*." + s : s;
    }

    private static List<String> toStringList(final JSONArray array) {
        final List<String> ret = new ArrayList<>();
        if (null == array) {
            return ret;
        }
        for (int i = 0; i < array.length(); i++) {
            final String value = array.optString(i, "");
            if (StringUtils.isNotBlank(value)) {
                ret.add(value);
            }
        }
        return ret;
    }

    private static String extractHost(final String url) {
        if (StringUtils.isBlank(url)) {
            return null;
        }
        String s = StringUtils.trim(url);
        if (s.startsWith("//")) {
            s = "http:" + s;
        }
        try {
            final URI uri = new URI(s);
            final String host = uri.getHost();
            if (StringUtils.isNotBlank(host)) {
                return StringUtils.lowerCase(host);
            }
        } catch (final Exception ignored) {
        }
        final String withoutQuery = StringUtils.substringBefore(StringUtils.substringBefore(s, "?"), "#");
        final int schemeIdx = withoutQuery.indexOf("://");
        if (schemeIdx < 0) {
            return null;
        }
        String authority = StringUtils.substringBefore(withoutQuery.substring(schemeIdx + 3), "/");
        authority = StringUtils.substringAfterLast(authority, "@");
        if (authority.startsWith("[")) {
            final int end = authority.indexOf(']');
            if (end > 0) {
                return StringUtils.lowerCase(authority.substring(1, end));
            }
        }
        final int colonIdx = authority.indexOf(':');
        if (colonIdx >= 0) {
            authority = authority.substring(0, colonIdx);
        }
        return StringUtils.isNotBlank(authority) ? StringUtils.lowerCase(authority) : null;
    }

    private static boolean domainMatches(final String host, final List<String> domains) {
        if (StringUtils.isBlank(host) || null == domains) {
            return false;
        }
        for (final String rawDomain : domains) {
            if (StringUtils.isBlank(rawDomain)) {
                continue;
            }
            final String domain = StringUtils.lowerCase(StringUtils.trim(rawDomain));
            if (domain.startsWith("*.")) {
                final String bare = domain.substring(2);
                if (host.equals(bare) || host.endsWith("." + bare)) {
                    return true;
                }
            } else if (host.equals(domain)) {
                return true;
            }
        }
        return false;
    }

    private static String classifyImageURL(final String url, final List<String> localDomains,
                                           final List<String> cloudDomains) {
        final String host = extractHost(url);
        if (StringUtils.isBlank(host)) {
            return LocalUploadProcessor.isLocalImageURL(url) ? "local" : "other";
        }
        if (domainMatches(host, localDomains)) {
            return "local";
        }
        if (domainMatches(host, cloudDomains)) {
            return "ld246";
        }
        return "other";
    }

    private static void addURLByKey(final Map<String, String> target, final String url) {
        if (StringUtils.isBlank(url)) {
            return;
        }
        final String trimmed = StringUtils.trim(url);
        final String key = canonicalURLKey(trimmed);
        if (null != key && !target.containsKey(key)) {
            target.put(key, trimmed);
        }
    }

    private static void appendCloudLine(final StringBuilder sb, final String label, final String url) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(label).append('|').append(url);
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
            final String localKey = canonicalURLKey(localURL);
            for (final JSONObject image : all) {
                if (null != localKey && candidateURLKeys(image).contains(localKey)) {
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
            final String cloudKey = canonicalURLKey(cloudURL);
            for (final JSONObject image : all) {
                if (null != cloudKey && candidateURLKeys(image).contains(cloudKey)) {
                    return;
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
     * URL matching ignores scheme/host differences of local image URLs so that a local image
     * written as http/https or under another domain still reuses the original local record.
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
            final Map<String, List<JSONObject>> byKey = new LinkedHashMap<>();
            for (final JSONObject image : all) {
                for (final String key : candidateURLKeys(image)) {
                    if (StringUtils.isBlank(key)) {
                        continue;
                    }
                    byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(image);
                }
            }
            final List<JSONObject> toUpdate = new ArrayList<>();
            final List<JSONObject> toAdd = new ArrayList<>();
            final Set<String> coveredKeys = new HashSet<>();
            final Map<String, String> matchedByOId = new LinkedHashMap<>();
            final Set<String> ownerOIds = new HashSet<>();
            for (final String url : urls) {
                final String key = canonicalURLKey(url);
                if (StringUtils.isBlank(key)) {
                    continue;
                }
                final List<JSONObject> candidates = byKey.get(key);
                if (null == candidates || candidates.isEmpty()) {
                    continue;
                }
                final JSONObject owner = chooseOwner(candidates, key, Collections.singleton(articleId));
                if (null == owner) {
                    continue;
                }
                final String ownerOId = owner.optString(Keys.OBJECT_ID);
                if (!matchedByOId.containsKey(ownerOId)) {
                    matchedByOId.put(ownerOId, url);
                }
                coveredKeys.add(key);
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
                final String key = canonicalURLKey(url);
                if (StringUtils.isBlank(key) || coveredKeys.contains(key)) {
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
                coveredKeys.add(key);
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
        return switchAll(target, currentUser, null);
    }

    /**
     * Switches all article-associated images and article links to the target image bed.
     *
     * @param target           "local" or "ld246"
     * @param currentUser      the specified current user
     * @param progressListener optional progress listener invoked while processing images
     * @return result JSON with processed/skipped/failed counts
     */
    public JSONObject switchAll(final String target, final JSONObject currentUser,
                                final Consumer<JSONObject> progressListener) {
        if (!"local".equals(target) && !"ld246".equals(target) && !"other".equals(target)) {
            return fail("未知的目标图床");
        }
        final JSONObject ret = new JSONObject();
        int processed = 0;
        int skipped = 0;
        int failed = 0;
        int total = 0;
        final JSONArray errors = new JSONArray();

        try {
            final JSONObject bedDomains = loadEffectiveBedDomains();
            final List<String> localDomains = toStringList(bedDomains.optJSONArray("local"));
            final List<String> cloudDomains = toStringList(bedDomains.optJSONArray("ld246"));
            final Map<String, JSONObject> articles = loadArticles();
            final Map<String, String> contents = loadContents(articles);
            final List<JSONObject> all = getAll();
            final Map<String, Set<String>> urlArticles = urlArticlesMap(contents);
            final Map<String, JSONObject> urlOwner = resolveURLOwners(all, urlArticles);
            final Map<String, Set<String>> actualURLs = actualURLsByKey(contents);
            final Set<String> touchedOIds = new HashSet<>();
            total = all.size();
            notifyProgress(progressListener, total, processed, skipped, failed);
            for (final JSONObject image : all) {
                final Set<String> articleIds = usedArticles(image, urlOwner, urlArticles);
                if (articleIds.isEmpty()) {
                    skipped++;
                    notifyProgress(progressListener, total, processed, skipped, failed);
                    continue;
                }
                if (!hasTargetURL(image, target, localDomains, cloudDomains)) {
                    skipped++;
                    notifyProgress(progressListener, total, processed, skipped, failed);
                    continue;
                }
                try {
                    final String targetURL = ensureTargetURL(image, target, currentUser, localDomains, cloudDomains);
                    final Map<String, String> replacements = buildReplacements(image, targetURL, actualURLs);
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
                notifyProgress(progressListener, total, processed, skipped, failed);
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
                transaction.commit();
            } catch (final Exception e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
            if ("local".equals(target) || "ld246".equals(target)) {
                final JSONObject option = new JSONObject();
                option.put(Keys.OBJECT_ID, Option.ID_C_IMAGE_BED);
                option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_PREFERENCE);
                option.put(Option.OPTION_VALUE, target);
                optionMgmtService.addOrUpdateOption(option);
            }
            Statics.clear();
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Switches all images failed", e);
            return fail("切换失败：" + e.getMessage());
        }

        ret.put("succ", true);
        ret.put("total", total);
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
        if (!"local".equals(target) && !"ld246".equals(target) && !"other".equals(target)) {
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
            final JSONObject bedDomains = loadEffectiveBedDomains();
            final List<String> localDomains = toStringList(bedDomains.optJSONArray("local"));
            final List<String> cloudDomains = toStringList(bedDomains.optJSONArray("ld246"));
            final Map<String, JSONObject> articles = loadArticles();
            final Map<String, String> contents = loadContents(articles);
            final List<JSONObject> all = getAll();
            final Map<String, Set<String>> urlArticles = urlArticlesMap(contents);
            final Map<String, JSONObject> urlOwner = resolveURLOwners(all, urlArticles);
            final Map<String, Set<String>> actualURLs = actualURLsByKey(contents);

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
                    final String targetURL = ensureTargetURL(image, target, currentUser, localDomains, cloudDomains);
                    final Map<String, String> replacements = buildReplacements(image, targetURL, actualURLs);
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

    private JSONObject loadEffectiveBedDomains() {
        final JSONObject ret = new JSONObject();
        JSONArray local = new JSONArray();
        JSONArray ld246 = new JSONArray();
        try {
            final JSONObject saved = loadSavedImageBedDomains();
            if (null != saved) {
                local = normalizeDomains(saved.opt("local"));
                ld246 = normalizeDomains(saved.opt("ld246"));
            }
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Loads effective image bed domains failed", e);
        }
        if (null == ld246 || 0 == ld246.length()) {
            ld246 = new JSONArray();
            ld246.put(DEFAULT_CLOUD_DOMAIN);
        }
        ret.put("local", null == local ? new JSONArray() : local);
        ret.put("ld246", ld246);
        return ret;
    }

    private static boolean hasTargetURL(final JSONObject image, final String target,
                                        final List<String> localDomains, final List<String> cloudDomains) {
        final List<String[]> entries = parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS));
        if ("other".equals(target)) {
            for (final String[] entry : entries) {
                if ("other".equals(classifyImageURL(entry[1], localDomains, cloudDomains))) {
                    return true;
                }
            }
            return false;
        }
        return StringUtils.isNotBlank(image.optString(ImageInfo.LOCAL_URL)) || !entries.isEmpty();
    }

    private String ensureTargetURL(final JSONObject image, final String target, final JSONObject currentUser,
                                   final List<String> localDomains, final List<String> cloudDomains) throws Exception {
        final List<String[]> entries = parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS));
        final String usedURL = image.optString(ImageInfo.USED_URL);

        if ("local".equals(target)) {
            if (StringUtils.isBlank(image.optString(ImageInfo.LOCAL_URL))) {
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

        if ("other".equals(target)) {
            final List<String[]> otherEntries = new ArrayList<>();
            for (final String[] entry : entries) {
                if ("other".equals(classifyImageURL(entry[1], localDomains, cloudDomains))) {
                    otherEntries.add(entry);
                }
            }
            if (otherEntries.isEmpty()) {
                throw new IllegalStateException("该图片没有其他图床地址");
            }
            for (final String[] entry : otherEntries) {
                if (StringUtils.equals(usedURL, entry[1])) {
                    return entry[1];
                }
            }
            return otherEntries.get(0)[1];
        }

        // Target is the LianDi image bed: reuse an existing LianDi-typed cloud URL when present,
        // otherwise upload the local file (or the downloadable other cloud URL) to LianDi.
        final List<String[]> ld246Entries = new ArrayList<>();
        for (final String[] entry : entries) {
            if ("ld246".equals(classifyImageURL(entry[1], localDomains, cloudDomains))) {
                ld246Entries.add(entry);
            }
        }
        if (!ld246Entries.isEmpty()) {
            String targetURL = ld246Entries.get(0)[1];
            for (final String[] entry : ld246Entries) {
                if (StringUtils.equals(usedURL, entry[1])) {
                    targetURL = entry[1];
                    break;
                }
            }
            relabelCloudURL(image, targetURL, CLOUD_LABEL_LD246);
            return targetURL;
        }

        byte[] data = null;
        String filename = null;
        final String localURL = image.optString(ImageInfo.LOCAL_URL);
        if (StringUtils.isNotBlank(localURL)) {
            final Path file = LocalUploadProcessor.resolveLocalURL(localURL);
            if (null != file) {
                data = Files.readAllBytes(file);
                filename = file.getFileName().toString();
            }
        }
        if (null == data) {
            String sourceURL = null;
            if (StringUtils.isNotBlank(usedURL)) {
                for (final String[] entry : entries) {
                    if (StringUtils.equals(usedURL, entry[1])) {
                        sourceURL = entry[1];
                        break;
                    }
                }
            }
            if (null == sourceURL && !entries.isEmpty()) {
                sourceURL = entries.get(0)[1];
            }
            if (null == sourceURL) {
                throw new IllegalStateException(StringUtils.isNotBlank(localURL) ?
                        "本地图片文件不存在：" + localURL : "本地和云图床地址均为空");
            }
            final ImageFetcher.ImageResult fetched = ImageFetcher.fetchImage(sourceURL);
            data = fetched.getBytes();
            filename = fetchedFilename(fetched, sourceURL);
        }
        final String[] uploaded = uploadBytesToLd246(data, filename, currentUser);
        image.put(ImageInfo.CLOUD_URLS, appendCloudEntry(image.optString(ImageInfo.CLOUD_URLS), uploaded[0], uploaded[1]));
        if (StringUtils.isBlank(image.optString(ImageInfo.UPLOAD_TIME))) {
            image.put(ImageInfo.UPLOAD_TIME, System.currentTimeMillis());
        }
        return uploaded[1];
    }

    private static void relabelCloudURL(final JSONObject image, final String url, final String label) {
        final List<String[]> entries = parseCloudEntries(image.optString(ImageInfo.CLOUD_URLS));
        boolean changed = false;
        final StringBuilder sb = new StringBuilder();
        for (final String[] entry : entries) {
            String entryLabel = entry[0];
            if (StringUtils.equals(entry[1], url) && !StringUtils.equals(entryLabel, label)) {
                entryLabel = label;
                changed = true;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(entryLabel).append('|').append(entry[1]);
        }
        if (changed) {
            image.put(ImageInfo.CLOUD_URLS, sb.toString());
        }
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
        final ImageFetcher.ImageResult fetched = ImageFetcher.fetchImage(cloudURL);
        return LocalUploadProcessor.saveLocalImage(fetched.getBytes(), fetchedFilename(fetched, cloudURL));
    }

    private static String fetchedFilename(final ImageFetcher.ImageResult fetched, final String preferredURL) {
        String filename = cloudLabel(preferredURL);
        String ext = StringUtils.lowerCase(StringUtils.substringAfterLast(filename, "."));
        if (!LocalUploadProcessor.isAllowedImageExtension(ext)) {
            final String fetchedName = cloudLabel(fetched.getUrl());
            final String fetchedExt = StringUtils.lowerCase(StringUtils.substringAfterLast(fetchedName, "."));
            if (LocalUploadProcessor.isAllowedImageExtension(fetchedExt)) {
                filename = fetchedName;
            } else {
                final String base = StringUtils.defaultIfBlank(StringUtils.substringBeforeLast(filename, "."), "image");
                final String ctExt = ImageFetcher.extensionForContentType(fetched.getContentType());
                filename = base + "." + StringUtils.defaultIfBlank(ctExt, "png");
            }
        }
        return filename;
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

    private static Set<String> candidateURLKeys(final JSONObject image) {
        final Set<String> ret = new LinkedHashSet<>();
        for (final String candidate : candidateURLs(image)) {
            final String key = canonicalURLKey(candidate);
            if (StringUtils.isNotBlank(key)) {
                ret.add(key);
            }
        }
        return ret;
    }

    /**
     * Builds a stable matching key for a URL. Local image URLs are keyed by storage relative path
     * so scheme/host differences (http/https, www/blog) still match; other URLs ignore scheme and
     * host case.
     */
    private static String canonicalURLKey(final String url) {
        if (StringUtils.isBlank(url)) {
            return null;
        }
        final String trimmed = StringUtils.trim(url);
        final String localPath = LocalUploadProcessor.localRelativePath(trimmed);
        if (StringUtils.isNotBlank(localPath)) {
            return "local:" + localPath;
        }
        final String host = extractHost(trimmed);
        final String path = StringUtils.defaultString(LocalUploadProcessor.urlPath(trimmed));
        if (StringUtils.isNotBlank(host)) {
            final String withoutFragment = StringUtils.substringBefore(trimmed, "#");
            final String query = StringUtils.substringAfter(withoutFragment, "?");
            return "remote://" + StringUtils.lowerCase(host) + path +
                    (StringUtils.isNotBlank(query) ? "?" + query : "");
        }
        return "raw:" + trimmed;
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
     * Builds a canonical URL key to article IDs index from the actual article contents.
     */
    private static Map<String, Set<String>> urlArticlesMap(final Map<String, String> contents) {
        final Map<String, Set<String>> ret = new HashMap<>();
        for (final Map.Entry<String, String> entry : contents.entrySet()) {
            for (final String url : extractImageURLs(entry.getValue())) {
                final String key = canonicalURLKey(url);
                if (StringUtils.isNotBlank(key)) {
                    ret.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(entry.getKey());
                }
            }
        }
        return ret;
    }

    /**
     * Builds a canonical URL key to actual URL strings index from the actual article contents.
     */
    private static Map<String, Set<String>> actualURLsByKey(final Map<String, String> contents) {
        final Map<String, Set<String>> ret = new HashMap<>();
        for (final Map.Entry<String, String> entry : contents.entrySet()) {
            for (final String url : extractImageURLs(entry.getValue())) {
                final String key = canonicalURLKey(url);
                if (StringUtils.isNotBlank(key)) {
                    ret.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(url);
                }
            }
        }
        return ret;
    }

    private static Map<String, String> buildReplacements(final JSONObject image, final String targetURL,
                                                         final Map<String, Set<String>> actualURLsByKey) {
        final Map<String, String> ret = new LinkedHashMap<>();
        final String targetKey = canonicalURLKey(targetURL);
        final Set<String> sourceURLs = new LinkedHashSet<>(candidateURLs(image));
        for (final String key : candidateURLKeys(image)) {
            final Set<String> actual = actualURLsByKey.get(key);
            if (null != actual) {
                sourceURLs.addAll(actual);
            }
        }
        for (final String source : sourceURLs) {
            if (StringUtils.isBlank(source) || StringUtils.equals(source, targetURL)) {
                continue;
            }
            final String sourceKey = canonicalURLKey(source);
            if (StringUtils.isNotBlank(targetKey) && StringUtils.equals(targetKey, sourceKey)) {
                continue;
            }
            ret.put(source, targetURL);
        }
        return ret;
    }

    private static void notifyProgress(final Consumer<JSONObject> listener, final int total,
                                       final int processed, final int skipped, final int failed) {
        if (null == listener) {
            return;
        }
        try {
            listener.accept(new JSONObject()
                    .put("total", total)
                    .put("processed", processed)
                    .put("skipped", skipped)
                    .put("failed", failed));
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Notifies image task progress failed", e);
        }
    }

    /**
     * Resolves the owner record of each URL key. When several records share one URL (the same image
     * content uploaded and de-duplicated by the cloud image bed), the URL belongs to a single
     * record: the one whose usedURL already points to it, otherwise one already associated with
     * the using articles, otherwise the earliest record.
     */
    private static Map<String, JSONObject> resolveURLOwners(final List<JSONObject> all,
                                                            final Map<String, Set<String>> urlArticles) {
        final Map<String, List<JSONObject>> candidates = new LinkedHashMap<>();
        for (final JSONObject image : all) {
            for (final String key : candidateURLKeys(image)) {
                candidates.computeIfAbsent(key, k -> new ArrayList<>()).add(image);
            }
        }
        final Map<String, JSONObject> ret = new HashMap<>();
        for (final Map.Entry<String, List<JSONObject>> entry : candidates.entrySet()) {
            ret.put(entry.getKey(), chooseOwner(entry.getValue(), entry.getKey(), urlArticles.get(entry.getKey())));
        }
        return ret;
    }

    private static JSONObject chooseOwner(final List<JSONObject> candidates, final String urlKey, final Set<String> articles) {
        JSONObject best = null;
        for (final JSONObject image : candidates) {
            if (StringUtils.equals(canonicalURLKey(image.optString(ImageInfo.USED_URL)), urlKey) &&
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
     * Gets IDs of the articles that actually use the specified image (only URL keys owned by it count).
     */
    private static Set<String> usedArticles(final JSONObject image, final Map<String, JSONObject> urlOwner,
                                            final Map<String, Set<String>> urlArticles) {
        final Set<String> ret = new LinkedHashSet<>();
        for (final String key : candidateURLKeys(image)) {
            if (urlOwner.get(key) != image) {
                continue;
            }
            final Set<String> ids = urlArticles.get(key);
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
            String matchedKey = null;
            final Set<String> articles = new LinkedHashSet<>();
            for (final String candidate : candidateURLs(image)) {
                final String key = canonicalURLKey(candidate);
                if (StringUtils.isBlank(key) || urlOwner.get(key) != image) {
                    continue;
                }
                final Set<String> ids = urlArticles.get(key);
                if (null != ids && !ids.isEmpty()) {
                    if (null == matchedKey) {
                        matchedKey = key;
                    }
                    articles.addAll(ids);
                }
            }
            String newUsedURL = "";
            if (null != matchedKey) {
                final String existingUsedURL = image.optString(ImageInfo.USED_URL);
                if (StringUtils.equals(matchedKey, canonicalURLKey(existingUsedURL))) {
                    newUsedURL = existingUsedURL;
                } else {
                    for (final String candidate : candidateURLs(image)) {
                        if (StringUtils.equals(matchedKey, canonicalURLKey(candidate))) {
                            newUsedURL = candidate;
                            break;
                        }
                    }
                }
            }
            final String newArticleIds = articles.isEmpty() ? "" : joinArticleIds(articles);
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
