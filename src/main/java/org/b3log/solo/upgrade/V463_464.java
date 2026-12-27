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
package org.b3log.solo.upgrade;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Keys;
import org.b3log.latke.ioc.BeanManager;
import org.b3log.latke.repository.Transaction;
import org.b3log.latke.repository.jdbc.util.Connections;
import org.b3log.solo.cache.ArticleCache;
import org.b3log.solo.model.Option;
import org.b3log.solo.repository.OptionRepository;
import org.b3log.solo.service.ArticleStatService;
import org.b3log.solo.service.OptionMgmtService;
import org.b3log.solo.util.Statics;
import org.json.JSONObject;

import java.sql.Connection;

/**
 * Upgrade script from v4.6.3 to v4.6.4.
 * <p>
 * Adds the view count and comment count columns back to the article table and merges historical counts from
 * ld246 (uvstat views and vcomment comment counts). A failure while contacting ld246 never fails the upgrade:
 * counts stay local and the scheduled task retries the merge later.
 * </p>
 *
 * @author maxf
 * @since 4.6.4
 */
public final class V463_464 {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(V463_464.class);

    /**
     * Performs upgrade from v4.6.3 to v4.6.4.
     *
     * @throws Exception upgrade fails
     */
    public static void perform() throws Exception {
        final String fromVer = "4.6.3";
        final String toVer = "4.6.4";
        LOGGER.log(Level.INFO, "Upgrading from version [" + fromVer + "] to version [" + toVer + "]....");
        final BeanManager beanManager = BeanManager.getInstance();
        final OptionRepository optionRepository = beanManager.getReference(OptionRepository.class);
        final ArticleStatService articleStatService = beanManager.getReference(ArticleStatService.class);
        final OptionMgmtService optionMgmtService = beanManager.getReference(OptionMgmtService.class);
        final ArticleCache articleCache = beanManager.getReference(ArticleCache.class);

        try (final Connection conn = Connections.getConnection()) {
            ArticleStatService.ensureColumns(conn);
        }
        articleStatService.initViewMergeCutoffIfAbsent();
        articleStatService.ensureSyncIntervalOptionIfAbsent();
        articleCache.clear();

        JSONObject syncResult;
        try {
            syncResult = articleStatService.syncFromLdCounts();
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Merges ld246 article stats failed during upgrade, will retry later", e);
            syncResult = new JSONObject().put("succ", false).put("msg", e.getMessage());
        }
        LOGGER.log(Level.INFO, "Merged ld246 article stats [" + syncResult + "]");

        long totalViews = 0;
        try {
            totalViews = articleStatService.getTotalViewCount();
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Calculates total article views failed during upgrade", e);
        }
        try {
            final JSONObject statOpt = new JSONObject();
            statOpt.put(Keys.OBJECT_ID, Option.ID_C_STATISTIC_BLOG_VIEW_COUNT);
            statOpt.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_STATISTIC);
            statOpt.put(Option.OPTION_VALUE, String.valueOf(totalViews));
            optionMgmtService.addOrUpdateOption(statOpt);
        } catch (final Exception e) {
            LOGGER.log(Level.WARN, "Updates statistic blog view count option failed during upgrade", e);
        }

        try {
            final Transaction transaction = optionRepository.beginTransaction();
            final JSONObject versionOpt = optionRepository.get(Option.ID_C_VERSION);
            versionOpt.put(Option.OPTION_VALUE, toVer);
            optionRepository.update(Option.ID_C_VERSION, versionOpt);
            transaction.commit();
            Statics.clear();
            LOGGER.log(Level.INFO, "Upgraded from version [" + fromVer + "] to version [" + toVer + "] successfully");
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Upgrade failed!", e);
            throw new Exception("Upgrade failed from version [" + fromVer + "] to version [" + toVer + "]");
        }
    }
}
