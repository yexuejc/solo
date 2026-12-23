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
import org.b3log.solo.model.Option;
import org.b3log.solo.repository.OptionRepository;
import org.b3log.solo.util.Statics;
import org.json.JSONObject;

/**
 * Upgrade script from v4.4.0 to v4.5.0.
 *
 * @author maxf
 * @since 4.5.0
 */
public final class V440_450 {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(V440_450.class);

    /**
     * Performs upgrade from v4.4.0 to v4.5.0.
     *
     * @throws Exception upgrade fails
     */
    public static void perform() throws Exception {
        final String fromVer = "4.4.0";
        final String toVer = "4.5.0";
        LOGGER.log(Level.INFO, "Upgrading from version [" + fromVer + "] to version [" + toVer + "]....");
        final BeanManager beanManager = BeanManager.getInstance();
        final OptionRepository optionRepository = beanManager.getReference(OptionRepository.class);
        try {
            final Transaction transaction = optionRepository.beginTransaction();
            final JSONObject versionOpt = optionRepository.get(Option.ID_C_VERSION);
            versionOpt.put(Option.OPTION_VALUE, toVer);
            optionRepository.update(Option.ID_C_VERSION, versionOpt);

            // Adds image bed options with default values for existing databases
            addOptionIfAbsent(optionRepository, Option.ID_C_IMAGE_BED, Option.DefaultPreference.DEFAULT_IMAGE_BED);
            addOptionIfAbsent(optionRepository, Option.ID_C_LOCAL_IMAGE_PATH, "");
            addOptionIfAbsent(optionRepository, Option.ID_C_LOCAL_IMAGE_URL_PREFIX, "");
            addOptionIfAbsent(optionRepository, Option.ID_C_LOCAL_IMAGE_MAX_SIZE, Option.DefaultPreference.DEFAULT_LOCAL_IMAGE_MAX_SIZE);
            addOptionIfAbsent(optionRepository, Option.ID_C_LOCAL_IMAGE_PATH_RULE, Option.DefaultPreference.DEFAULT_LOCAL_IMAGE_PATH_RULE);

            transaction.commit();
            Statics.clear();
            LOGGER.log(Level.INFO, "Upgraded from version [" + fromVer + "] to version [" + toVer + "] successfully");
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Upgrade failed!", e);
            throw new Exception("Upgrade failed from version [" + fromVer + "] to version [" + toVer + "]");
        }
    }

    /**
     * Adds the specified option if absent.
     *
     * @param optionRepository the specified option repository
     * @param id               the specified option id
     * @param value            the specified option value
     * @throws Exception exception
     */
    private static void addOptionIfAbsent(final OptionRepository optionRepository, final String id, final String value) throws Exception {
        if (null != optionRepository.get(id)) {
            return;
        }

        final JSONObject opt = new JSONObject();
        opt.put(Keys.OBJECT_ID, id);
        opt.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_PREFERENCE);
        opt.put(Option.OPTION_VALUE, value);
        optionRepository.add(opt);
    }
}
