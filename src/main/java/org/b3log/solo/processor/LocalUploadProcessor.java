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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Local image bed upload and serving processor.
 *
 * @author maxf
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
     * Determines whether the specified URL points to the local image bed.
     *
     * @param url the specified URL
     * @return {@code true} if it is a local image bed URL
     */
    public static boolean isLocalImageURL(final String url) {
        if (StringUtils.isBlank(url)) {
            return false;
        }
        final String prefix = Solos.getLocalImageURLPrefix() + "/";
        final String legacyPrefix = StringUtils.removeEnd(Latkes.getServePath(), "/") + "/uploads/";
        return url.startsWith(prefix) || url.startsWith(legacyPrefix) || url.startsWith("/uploads/");
    }

    /**
     * Resolves a local image bed URL to an existing regular file.
     *
     * @param url the specified URL
     * @return file path, or {@code null} if not a valid local image file
     */
    public static Path resolveLocalURL(final String url) {
        if (!isLocalImageURL(url)) {
            return null;
        }
        final String prefix = Solos.getLocalImageURLPrefix() + "/";
        final String legacyPrefix = StringUtils.removeEnd(Latkes.getServePath(), "/") + "/uploads/";
        String relative;
        if (url.startsWith(prefix)) {
            relative = StringUtils.substringAfter(url, prefix);
        } else if (url.startsWith(legacyPrefix)) {
            relative = StringUtils.substringAfter(url, legacyPrefix);
        } else {
            relative = StringUtils.substringAfter(url, "/uploads/");
        }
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
