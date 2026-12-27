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

import org.b3log.solo.AbstractTestCase;
import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Tests for {@link ArticleStatService} helper logic (merging and URL normalization).
 *
 * @author maxf
 * @since 4.6.4
 */
public class ArticleStatServiceTestCase extends AbstractTestCase {

    /**
     * Tests {@link ArticleStatService#mergeValue(int, int, int)}.
     */
    @Test
    public void mergeValue() {
        // First merge: ld246 historical value becomes the total and the baseline
        Assert.assertEquals(ArticleStatService.mergeValue(0, 0, 5), new int[]{5, 5});
        // Idempotent when neither side changed
        Assert.assertEquals(ArticleStatService.mergeValue(5, 5, 5), new int[]{5, 5});
        // Local increments are preserved when ld246 is unchanged
        Assert.assertEquals(ArticleStatService.mergeValue(6, 5, 5), new int[]{6, 5});
        // Local increments preserved across repeated merges
        Assert.assertEquals(ArticleStatService.mergeValue(8, 5, 5), new int[]{8, 5});
        // Remote growth covers local increments first: base 1, total 4 (3 local), remote 2 (+1) => 4
        Assert.assertEquals(ArticleStatService.mergeValue(4, 1, 2), new int[]{4, 2});
        // Remote growth overlaps all local increments: base 0, total 3 (3 local), remote 3 => 3
        Assert.assertEquals(ArticleStatService.mergeValue(3, 0, 3), new int[]{3, 3});
        // Remote growth exceeds local increments: base 5, total 6 (1 local), remote 9 => 9
        Assert.assertEquals(ArticleStatService.mergeValue(6, 5, 9), new int[]{9, 9});
        // Remote decrease: base 5, total 5, remote 3 => 3
        Assert.assertEquals(ArticleStatService.mergeValue(5, 5, 3), new int[]{3, 3});
        // Remote decrease with uncovered local increment: base 5, total 6, remote 3 => 3 + 1
        Assert.assertEquals(ArticleStatService.mergeValue(6, 5, 3), new int[]{4, 3});
        // Defensive: local total below baseline
        Assert.assertEquals(ArticleStatService.mergeValue(3, 5, 5), new int[]{5, 5});
        // New local-only counter with ld246 placeholder 0 stays local-only
        Assert.assertEquals(ArticleStatService.mergeValue(2, 0, 0), new int[]{2, 0});
    }

    /**
     * Tests {@link ArticleStatService#pathOf(String)} and {@link ArticleStatService#normalizeRelativePath(String)}.
     */
    @Test
    public void pathNormalization() {
        Assert.assertEquals(ArticleStatService.normalizeURLKey(" HTTPS://WWW.EXAMPLE.COM/A "), "https://www.example.com/a");
        Assert.assertEquals(ArticleStatService.pathOf("https://www.example.com/articles/2026/12/25/123.html"),
                "/articles/2026/12/25/123.html");
        Assert.assertEquals(ArticleStatService.pathOf("https://www.example.com/articles/2026/12/25/123.html?utm=1#top"),
                "/articles/2026/12/25/123.html");
        Assert.assertEquals(ArticleStatService.pathOf("https://www.example.com"), "/");
        Assert.assertEquals(ArticleStatService.pathOf("https://www.example.com/"), "/");
        Assert.assertEquals(ArticleStatService.pathOf("/hello-solo/"), "/hello-solo");
        Assert.assertEquals(ArticleStatService.normalizeRelativePath("Hello-Solo/"), "/hello-solo");
        // Percent-encoded path segments are decoded and compared case-insensitively
        Assert.assertEquals(ArticleStatService.pathOf("https://www.example.com/tags/%E6%8A%80%E6%9C%AF/"),
                "/tags/技术");
        Assert.assertEquals(ArticleStatService.pathOf("/tags/技术"), "/tags/技术");
    }
}
