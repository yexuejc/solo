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
import org.b3log.latke.Latkes;
import org.b3log.latke.ioc.BeanManager;
import org.b3log.latke.repository.Transaction;
import org.b3log.latke.repository.jdbc.util.Connections;
import org.b3log.solo.model.ImageInfo;
import org.b3log.solo.model.Option;
import org.b3log.solo.repository.OptionRepository;
import org.b3log.solo.service.ImageInfoMgmtService;
import org.b3log.solo.util.ImageInfoTable;
import org.b3log.solo.util.Statics;
import org.json.JSONObject;

import java.sql.Connection;

/**
 * Upgrade script from v4.5.1 to v4.6.0.
 *
 * @author maxf
 * @since 4.6.0
 */
public final class V450_460 {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(V450_460.class);

    /**
     * Performs upgrade from v4.5.1 to v4.6.0.
     *
     * @throws Exception upgrade fails
     */
    public static void perform() throws Exception {
        final String fromVer = "4.5.1";
        final String toVer = "4.6.0";
        LOGGER.log(Level.INFO, "Upgrading from version [" + fromVer + "] to version [" + toVer + "]....");
        final BeanManager beanManager = BeanManager.getInstance();
        final OptionRepository optionRepository = beanManager.getReference(OptionRepository.class);
        try (final Connection conn = Connections.getConnection()) {
            ImageInfoTable.ensureTable(conn, Latkes.getLocalProperty("jdbc.tablePrefix") + "_" + ImageInfo.IMAGE_INFO);
        }

        final JSONObject migrateResult = beanManager.getReference(ImageInfoMgmtService.class).migrateLegacyImages();
        LOGGER.log(Level.INFO, "Migrated legacy article images [" + migrateResult + "]");
        if (!migrateResult.optBoolean("succ")) {
            throw new Exception("Migrate legacy article images failed: " + migrateResult.optString("msg"));
        }

        final Transaction transaction = optionRepository.beginTransaction();
        try {
            final JSONObject versionOpt = optionRepository.get(Option.ID_C_VERSION);
            versionOpt.put(Option.OPTION_VALUE, toVer);
            optionRepository.update(Option.ID_C_VERSION, versionOpt);
            transaction.commit();
            Statics.clear();
            LOGGER.log(Level.INFO, "Upgraded from version [" + fromVer + "] to version [" + toVer + "] successfully");
        } catch (final Exception e) {
            if (transaction.isActive()) {
                transaction.rollback();
            }
            LOGGER.log(Level.ERROR, "Upgrade failed!", e);
            throw new Exception("Upgrade failed from version [" + fromVer + "] to version [" + toVer + "]");
        }
    }
}
