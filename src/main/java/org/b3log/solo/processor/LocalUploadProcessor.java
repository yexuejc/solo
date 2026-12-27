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
package org.b3log.solo.processor;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Keys;
import org.b3log.latke.Latkes;
import org.b3log.latke.http.FileUpload;
import org.b3log.latke.http.Request;
import org.b3log.latke.http.RequestContext;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.ioc.Singleton;
import org.b3log.latke.service.LangPropsService;
import org.b3log.solo.model.Common;
import org.b3log.solo.service.ImageInfoMgmtService;
import org.b3log.solo.util.Solos;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Local image bed upload and serving processor.
 *
 * @author maxf
 * @since 4.5.0
 */
@Singleton
public class LocalUploadProcessor {

    private static final Logger LOGGER = LogManager.getLogger(LocalUploadProcessor.class);

    @Inject
    private LangPropsService langPropsService;

    /**
     * Image info management service.
     */
    @Inject
    private ImageInfoMgmtService imageInfoMgmtService;

    private static final Set<String> ALLOWED_EXTENSIONS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "avif"));

    /**
     * Checks whether the specified file extension is allowed for local images.
     *
     * @param ext the specified extension (case-insensitive, without dot)
     * @return {@code true} if allowed
     */
    public static boolean isAllowedImageExtension(final String ext) {
        return ALLOWED_EXTENSIONS.contains(StringUtils.lowerCase(StringUtils.trimToEmpty(ext)));
    }

    private static final Map<String, String> CONTENT_TYPES = new HashMap<>();

    static {
        CONTENT_TYPES.put("png", "image/png");
        CONTENT_TYPES.put("jpg", "image/jpeg");
        CONTENT_TYPES.put("jpeg", "image/jpeg");
        CONTENT_TYPES.put("gif", "image/gif");
        CONTENT_TYPES.put("webp", "image/webp");
        CONTENT_TYPES.put("bmp", "image/bmp");
        CONTENT_TYPES.put("ico", "image/x-icon");
        CONTENT_TYPES.put("avif", "image/avif");
    }

    /**
     * Handles multipart upload from Vditor / fetch upload.
     *
     * @param context the specified context
     */
    public void upload(final RequestContext context) {
        final JSONObject ret = Solos.newFail();
        context.renderJSONPretty(ret);

        final JSONObject currentUser = Solos.getCurrentUser(context);
        if (null == currentUser) {
            context.sendError(401);
            return;
        }
        final String token = context.header("X-Upload-Token");
        if (!Solos.verifyLocalUploadToken(token, currentUser)) {
            ret.put(Keys.MSG, "Invalid upload token");
            return;
        }
        if (!"local".equalsIgnoreCase(Solos.getImageBed())) {
            ret.put(Keys.MSG, langPropsService.get("imageBedLocalUploadDisabledLabel"));
            return;
        }

        final Request request = context.getRequest();
        List<FileUpload> files = request.getFileUploads("file[]");
        if (null == files || files.isEmpty()) {
            files = request.getFileUploads("file");
        }
        if (null == files || files.isEmpty()) {
            ret.put(Keys.MSG, "No file uploaded");
            return;
        }

        final JSONObject succMap = new JSONObject();
        final JSONObject errMap = new JSONObject();
        for (final FileUpload file : files) {
            final byte[] data = file.getData();
            final String originalName = Solos.sanitizeFilename(null == file.getFilename() ? "image" : file.getFilename());
            try {
                final String url = saveLocalImage(data, originalName);
                succMap.put(originalName, url);
            } catch (final IllegalArgumentException e) {
                errMap.put(originalName, e.getMessage());
            } catch (final Exception e) {
                LOGGER.log(Level.ERROR, "Writes local image failed [name=" + originalName + "]", e);
                errMap.put(originalName, "Write image failed");
            }
        }

        final JSONObject data = new JSONObject().put("succMap", succMap).put("errMap", errMap);
        for (final String key : succMap.keySet()) {
            imageInfoMgmtService.recordLocalUpload(succMap.optString(key));
        }
        ret.put(Common.DATA, data);
        if (succMap.isEmpty()) {
            ret.put(Keys.MSG, errMap.length() > 0 ? errMap.toString() : "Upload failed");
        } else {
            ret.put(Keys.CODE, 0);
            ret.put(Keys.MSG, "");
        }
    }

    /**
     * Saves an image to the configured local directory and returns its public URL.
     *
     * @param data         image bytes
     * @param originalName original filename (used for extension validation)
     * @return public URL of the saved image
     * @throws IOException if writing fails
     */
    public static String saveLocalImage(final byte[] data, final String originalName) throws IOException {
        final int maxSizeMB = Solos.getLocalImageMaxSizeMB();
        final long maxFileSize = maxSizeMB * 1024L * 1024L;
        final String ext = StringUtils.lowerCase(StringUtils.substringAfterLast(originalName, "."));
        if (null == data || 0 == data.length || data.length > maxFileSize || !ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("Invalid image or size exceeds " + maxSizeMB + "MB");
        }

        final String relativeDir = Solos.resolveLocalImagePathRule(Solos.getLocalImagePathRule(), LocalDate.now());
        final Path baseDir = Paths.get(Solos.getLocalImagePath()).toAbsolutePath().normalize();
        final Path targetDir = baseDir.resolve(relativeDir).normalize();
        if (!targetDir.startsWith(baseDir)) {
            throw new IllegalArgumentException("Invalid local image path");
        }

        Files.createDirectories(targetDir);
        final String savedName = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Files.write(targetDir.resolve(savedName), data);
        return Solos.getLocalImageURLPrefix() + "/" + relativeDir.replace('\\', '/') + "/" + savedName;
    }

    /**
     * Extracts the raw path part of the specified URL, ignoring scheme, host, query and fragment.
     *
     * @param url the specified URL
     * @return the URL path, or {@code null} if it cannot be determined
     */
    public static String urlPath(final String url) {
        if (StringUtils.isBlank(url)) {
            return null;
        }
        final String trimmed = StringUtils.trim(url);
        String normalized = trimmed;
        if (normalized.startsWith("//")) {
            normalized = "http:" + normalized;
        }
        if (normalized.startsWith("/")) {
            return StringUtils.substringBefore(StringUtils.substringBefore(normalized, "?"), "#");
        }
        try {
            final URI uri = new URI(normalized);
            final String path = uri.getRawPath();
            if (StringUtils.isNotBlank(path)) {
                return path;
            }
            if (StringUtils.isNotBlank(uri.getHost())) {
                return "/";
            }
        } catch (final Exception ignored) {
        }
        final String withoutQuery = StringUtils.substringBefore(StringUtils.substringBefore(normalized, "?"), "#");
        final int schemeIdx = withoutQuery.indexOf("://");
        if (schemeIdx >= 0) {
            final int slash = withoutQuery.indexOf('/', schemeIdx + 3);
            return slash >= 0 ? withoutQuery.substring(slash) : "/";
        }
        return null;
    }

    /**
     * Extracts the lower-case host part of the specified URL.
     *
     * @param url the specified URL
     * @return host, or {@code null} if the URL is relative or has no host
     */
    private static String urlHost(final String url) {
        if (StringUtils.isBlank(url)) {
            return null;
        }
        String s = StringUtils.trim(url);
        if (s.startsWith("//")) {
            s = "http:" + s;
        }
        if (s.startsWith("/")) {
            return null;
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

    /**
     * Cached local image URL rules.
     */
    private static volatile LocalURLRules cachedLocalURLRules;

    private static final class LocalURLRules {

        private final long time = System.currentTimeMillis();
        private final String prefixHost;
        private final Set<String> siteHosts = new HashSet<>();
        private final Set<String> siteRoots = new HashSet<>();
        private final boolean loopbackSite;
        private final Set<String> pathPrefixes = new LinkedHashSet<>();

        private LocalURLRules() {
            final String configuredPrefix = Solos.getLocalImageURLPrefix();
            this.prefixHost = urlHost(configuredPrefix);
            final String serverHost = urlHost("http://" + StringUtils.defaultString(Latkes.getServerHost()));
            final String serveHost = urlHost(Latkes.getServePath());
            addSiteHost(serverHost);
            addSiteHost(serveHost);
            if (StringUtils.isNotBlank(prefixHost)) {
                addSiteHost(prefixHost);
            }
            this.loopbackSite = isLoopbackHost(serverHost) || isLoopbackHost(serveHost);

            addPathPrefix(urlPath(configuredPrefix));
            addPathPrefix(urlPath(Latkes.getServePath() + "/uploads"));
            this.pathPrefixes.add("/uploads");
        }

        private void addSiteHost(final String host) {
            if (StringUtils.isBlank(host)) {
                return;
            }
            final String lower = StringUtils.lowerCase(host);
            if (this.siteHosts.add(lower)) {
                final String root = rootDomain(lower);
                if (StringUtils.isNotBlank(root)) {
                    this.siteRoots.add(root);
                }
            }
        }

        private void addPathPrefix(final String rawPath) {
            if (StringUtils.isBlank(rawPath)) {
                return;
            }
            final String normalized = StringUtils.removeEnd(rawPath, "/");
            if (StringUtils.isNotBlank(normalized)) {
                this.pathPrefixes.add(normalized);
            }
        }

        private boolean allowsHost(final String host) {
            if (StringUtils.isBlank(host)) {
                return true;
            }
            final String lower = StringUtils.lowerCase(host);
            if (this.siteHosts.contains(lower)) {
                return true;
            }
            if (this.loopbackSite && isLoopbackHost(lower)) {
                return true;
            }
            if (StringUtils.isNotBlank(this.prefixHost) && this.prefixHost.equals(lower)) {
                return true;
            }
            final String root = rootDomain(lower);
            return StringUtils.isNotBlank(root) && this.siteRoots.contains(root);
        }
    }

    private static boolean isLoopbackHost(final String host) {
        if (StringUtils.isBlank(host)) {
            return false;
        }
        final String lower = StringUtils.lowerCase(host);
        return "localhost".equals(lower) || "127.0.0.1".equals(lower) || "::1".equals(lower) ||
                lower.endsWith(".localhost");
    }

    private static String rootDomain(final String host) {
        if (StringUtils.isBlank(host) || isLoopbackHost(host) || host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$") ||
                host.contains(":")) {
            return null;
        }
        final String[] parts = StringUtils.split(host, ".");
        if (null == parts || parts.length < 2) {
            return null;
        }
        int idx = parts.length - 2;
        final String tld = parts[parts.length - 1];
        final String second = parts[idx];
        if (parts.length >= 3 && 2 == tld.length() &&
                ("com".equals(second) || "net".equals(second) || "org".equals(second) ||
                        "gov".equals(second) || "edu".equals(second) || "ac".equals(second) || "co".equals(second))) {
            idx--;
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = idx; i < parts.length; i++) {
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    /**
     * Clears the cached local image URL rules.
     */
    public static void resetLocalURLPathCache() {
        cachedLocalURLRules = null;
    }

    /**
     * Gets the cached local image URL rules, refreshing them every 5 seconds.
     *
     * @return local image URL rules
     */
    private static LocalURLRules localURLRules() {
        final LocalURLRules cached = cachedLocalURLRules;
        if (null != cached && 5000L > System.currentTimeMillis() - cached.time) {
            return cached;
        }
        final LocalURLRules rules = new LocalURLRules();
        cachedLocalURLRules = rules;
        return rules;
    }

    /**
     * Resolves the relative storage path of a local image URL, ignoring scheme and host so that
     * the same local image is recognized under the site's other domains (for example www vs blog)
     * or http/https. Third-party domains are never treated as local even when their path contains
     * {@code /uploads/}.
     *
     * @param url the specified URL
     * @return relative storage path, or {@code null} if not a local image URL path
     */
    public static String localRelativePath(final String url) {
        final String path = urlPath(url);
        if (StringUtils.isBlank(path)) {
            return null;
        }
        final LocalURLRules rules = localURLRules();
        if (!rules.allowsHost(urlHost(url))) {
            return null;
        }
        for (final String prefix : rules.pathPrefixes) {
            final String prefixWithSlash = prefix + "/";
            if (path.startsWith(prefixWithSlash)) {
                return path.substring(prefixWithSlash.length());
            }
        }
        return null;
    }

    /**
     * Determines whether the specified URL points to the local image bed.
     * <p>
     * Matching is based on the URL path and the site's own hosts instead of the full scheme/host
     * prefix, so local images remain local when accessed through another domain of the site (for
     * example www vs blog) or http/https, while third-party image URLs are not misclassified.
     * </p>
     *
     * @param url the specified URL
     * @return {@code true} if it is a local image bed URL
     */
    public static boolean isLocalImageURL(final String url) {
        return StringUtils.isNotBlank(localRelativePath(url));
    }

    /**
     * Resolves a local image bed URL to an existing regular file.
     *
     * @param url the specified URL
     * @return file path, or {@code null} if not a valid local image file
     */
    public static Path resolveLocalURL(final String url) {
        final String relative = localRelativePath(url);
        if (StringUtils.isBlank(relative) || relative.contains("..") || relative.contains("\\") || relative.contains("%")) {
            return null;
        }
        final Path baseDir = Paths.get(Solos.getLocalImagePath()).toAbsolutePath().normalize();
        final Path target = baseDir.resolve(relative).normalize();
        if (!target.startsWith(baseDir) || !Files.isRegularFile(target)) {
            return null;
        }
        return target;
    }

    /**
     * Serves locally uploaded images.
     *
     * @param context the specified context
     */
    public void serve(final RequestContext context) {
        final String uri = context.requestURI();
        final String relative = StringUtils.substringAfter(uri, "/uploads/");
        serveRelative(context, relative);
    }

    private void serveRelative(final RequestContext context, final String relative) {
        if (StringUtils.isBlank(relative) || relative.contains("..") || relative.contains("\\") || relative.contains("%")) {
            context.sendError(404);
            return;
        }
        final Path baseDir = Paths.get(Solos.getLocalImagePath()).toAbsolutePath().normalize();
        final Path target = baseDir.resolve(relative).normalize();
        if (!target.startsWith(baseDir) || !Files.isRegularFile(target)) {
            context.sendError(404);
            return;
        }
        final String ext = StringUtils.lowerCase(StringUtils.substringAfterLast(target.getFileName().toString(), "."));
        final String contentType = CONTENT_TYPES.get(ext);
        if (null == contentType) {
            context.sendError(404);
            return;
        }
        try {
            final byte[] bytes = Files.readAllBytes(target);
            context.getResponse().setContentType(contentType);
            context.getResponse().setHeader("Cache-Control", "public, max-age=31536000");
            context.getResponse().setHeader("X-Content-Type-Options", "nosniff");
            context.sendBytes(bytes);
        } catch (final IOException e) {
            LOGGER.log(Level.WARN, "Reads local image failed [path=" + target + "]", e);
            context.sendError(404);
        }
    }
}
