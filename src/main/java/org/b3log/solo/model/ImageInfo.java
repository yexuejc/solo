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
package org.b3log.solo.model;

/**
 * Image info model.
 *
 * @author maxf
 * @since 4.6.0
 */
public final class ImageInfo {

    /**
     * Repository name.
     */
    public static final String IMAGE_INFO = "image_info";

    /**
     * Auto increment numeric ID.
     */
    public static final String ID = "id";

    /**
     * Article IDs that use this image, separated by semicolons.
     */
    public static final String ARTICLE_ID = "articleId";

    /**
     * Local image bed URL.
     */
    public static final String LOCAL_URL = "localURL";

    /**
     * Cloud image bed URLs, one line per entry in "label|url" format.
     */
    public static final String CLOUD_URLS = "cloudURLs";

    /**
     * Upload timestamp in milliseconds.
     */
    public static final String UPLOAD_TIME = "uploadTime";

    /**
     * URL currently used in articles.
     */
    public static final String USED_URL = "usedURL";

    /**
     * User remark.
     */
    public static final String REMARK = "remark";

    /**
     * Whether the image is used in any article.
     */
    public static final String USED = "used";

    private ImageInfo() {
    }
}
