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
package org.b3log.solo.util;

import jodd.http.HttpRequest;
import jodd.http.HttpResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Fetches a remote image over HTTP(S). Redirects (301/302/303/307/308) are followed manually so
 * legacy image URLs (e.g. {@code img.hacpai.com} 301 to {@code b3logfile.com}) can be downloaded.
 * The final response is validated to be an image before its bytes are returned.
 *
 * @author maxf
 * @since 4.6.3
 */
public final class ImageFetcher {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(ImageFetcher.class);

    /**
     * Maximum redirects followed for one download.
     */
    public static final int MAX_REDIRECTS = 5;

    private static final int CONNECT_TIMEOUT_MS = 5000;

    private static final int READ_TIMEOUT_MS = 15000;

    private static final Set<Integer> REDIRECT_STATUS_CODES = new HashSet<>(Arrays.asList(301, 302, 303, 307, 308));

    private ImageFetcher() {
    }

    /**
     * Maximum allowed size of a downloaded image (20MB).
     */
    public static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;

    /**
     * Fetched image result.
     *
     * @author maxf
     * @since 4.6.3
     */
    public static final class ImageResult {

        private final String url;

        private final byte[] bytes;

        private final String contentType;

        ImageResult(final String url, final byte[] bytes, final String contentType) {
            this.url = url;
            this.bytes = bytes;
            this.contentType = contentType;
        }

        /**
         * Gets the final URL after following redirects.
         *
         * @return final URL
         */
        public String getUrl() {
            return url;
        }

        /**
         * Gets the image bytes.
         *
         * @return image bytes
         */
        public byte[] getBytes() {
            return bytes;
        }

        /**
         * Gets the response content type.
         *
         * @return content type
         */
        public String getContentType() {
            return contentType;
        }
    }

    /**
     * Fetches the image at the specified URL, following up to {@link #MAX_REDIRECTS} redirects and
     * verifying that the final response body is an image.
     *
     * @param url the specified image URL
     * @return fetched image result
     * @throws IOException              if the request fails
     * @throws IllegalArgumentException if the URL is invalid
     * @throws IllegalStateException    if redirect fails, status is not 200 or response is not an image
     */
    public static ImageResult fetchImage(final String url) throws IOException {
        String current = normalizeURL(url);
        final Set<String> visited = new HashSet<>();
        for (int redirects = 0; ; redirects++) {
            if (!visited.add(current)) {
                throw new IllegalStateException("图片地址重定向循环：" + current);
            }
            final HttpResponse res = HttpRequest.get(current).header("User-Agent", Solos.USER_AGENT).
                    connectionTimeout(CONNECT_TIMEOUT_MS).timeout(READ_TIMEOUT_MS).send();
            try {
                final int status = res.statusCode();
                if (REDIRECT_STATUS_CODES.contains(status)) {
                    final String location = StringUtils.trimToEmpty(res.header("Location"));
                    if (StringUtils.isBlank(location)) {
                        throw new IllegalStateException("重定向响应（" + status + "）缺少 Location 头");
                    }
                    if (redirects >= MAX_REDIRECTS) {
                        throw new IllegalStateException("图片地址重定向次数超过 " + MAX_REDIRECTS + " 次");
                    }
                    final String next = resolveRedirect(current, location);
                    LOGGER.log(Level.DEBUG, "Image URL redirected [from=" + current + ", status=" + status + ", to=" + next + "]");
                    current = next;
                    continue;
                }
                if (200 != status) {
                    throw new IllegalStateException("下载返回状态码 " + status);
                }
                final String contentLength = StringUtils.trimToEmpty(res.header("Content-Length"));
                if (StringUtils.isNotBlank(contentLength)) {
                    try {
                        if (Long.parseLong(contentLength) > MAX_IMAGE_BYTES) {
                            throw new IllegalStateException("图片超过 " + (MAX_IMAGE_BYTES / (1024 * 1024)) + "MB 限制");
                        }
                    } catch (final NumberFormatException ignored) {
                    }
                }
                final byte[] bytes = res.bodyBytes();
                if (null == bytes || bytes.length > MAX_IMAGE_BYTES) {
                    throw new IllegalStateException("图片超过 " + (MAX_IMAGE_BYTES / (1024 * 1024)) + "MB 限制");
                }
                final String contentType = StringUtils.trimToEmpty(res.contentType());
                if (!isImage(bytes, contentType)) {
                    throw new IllegalStateException("返回内容不是图片" +
                            (StringUtils.isBlank(contentType) ? "" : "（Content-Type: " + contentType + "）"));
                }
                return new ImageResult(current, bytes, contentType);
            } finally {
                res.close();
            }
        }
    }

    /**
     * Checks whether the bytes / content type represent an image.
     *
     * @param bytes       response body bytes
     * @param contentType response content type
     * @return {@code true} if it looks like an image
     */
    public static boolean isImage(final byte[] bytes, final String contentType) {
        if (null == bytes || 0 == bytes.length) {
            return false;
        }
        if (hasImageMagic(bytes)) {
            return true;
        }
        return false;
    }

    /**
     * Infers a file extension from the specified content type.
     *
     * @param contentType response content type
     * @return extension without dot, or empty string if unknown
     */
    public static String extensionForContentType(final String contentType) {
        final String ct = StringUtils.lowerCase(StringUtils.substringBefore(StringUtils.trimToEmpty(contentType), ";"));
        switch (ct) {
            case "image/png":
                return "png";
            case "image/jpeg":
            case "image/jpg":
            case "image/pjpeg":
                return "jpg";
            case "image/gif":
                return "gif";
            case "image/webp":
                return "webp";
            case "image/bmp":
            case "image/x-ms-bmp":
                return "bmp";
            case "image/x-icon":
            case "image/vnd.microsoft.icon":
                return "ico";
            case "image/avif":
                return "avif";
            default:
                return "";
        }
    }

    private static boolean hasImageMagic(final byte[] d) {
        // PNG
        if (d.length >= 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G'
                && d[4] == 0x0D && d[5] == 0x0A && d[6] == 0x1A && d[7] == 0x0A) {
            return true;
        }
        // JPEG
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return true;
        }
        // GIF
        if (d.length >= 6 && d[0] == 'G' && d[1] == 'I' && d[2] == 'F' && d[3] == '8'
                && (d[4] == '7' || d[4] == '9') && d[5] == 'a') {
            return true;
        }
        // BMP
        if (d.length >= 2 && d[0] == 'B' && d[1] == 'M') {
            return true;
        }
        // WEBP
        if (d.length >= 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') {
            return true;
        }
        // ICO
        if (d.length >= 4 && (d[0] & 0xFF) == 0x00 && (d[1] & 0xFF) == 0x00
                && ((d[2] & 0xFF) == 0x01 || (d[2] & 0xFF) == 0x02) && (d[3] & 0xFF) == 0x00) {
            return true;
        }
        // AVIF (ftypavif)
        return d.length >= 12 && d[4] == 'f' && d[5] == 't' && d[6] == 'y' && d[7] == 'p'
                && d[8] == 'a' && d[9] == 'v' && d[10] == 'i' && d[11] == 'f';
    }

    private static String normalizeURL(final String url) {
        final String trimmed = StringUtils.trimToEmpty(url);
        if (StringUtils.isBlank(trimmed)) {
            throw new IllegalArgumentException("图片地址为空");
        }
        final URL parsed;
        try {
            parsed = new URL(trimmed);
        } catch (final MalformedURLException e) {
            throw new IllegalArgumentException("图片地址不合法：" + trimmed);
        }
        final String protocol = StringUtils.lowerCase(parsed.getProtocol());
        if (!"http".equals(protocol) && !"https".equals(protocol)) {
            throw new IllegalArgumentException("仅支持 http/https 图片地址：" + trimmed);
        }
        if (StringUtils.isBlank(parsed.getHost())) {
            throw new IllegalArgumentException("图片地址不合法：" + trimmed);
        }
        return parsed.toString();
    }

    private static String resolveRedirect(final String base, final String location) {
        final URL target;
        try {
            target = new URL(new URL(base), location);
        } catch (final MalformedURLException e) {
            throw new IllegalStateException("重定向地址不合法：" + location);
        }
        final String protocol = StringUtils.lowerCase(target.getProtocol());
        if (!"http".equals(protocol) && !"https".equals(protocol)) {
            throw new IllegalStateException("重定向地址不合法：" + location);
        }
        if (StringUtils.isBlank(target.getHost())) {
            throw new IllegalStateException("重定向地址不合法：" + location);
        }
        return target.toString();
    }
}
