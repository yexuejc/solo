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
package org.b3log.solo.processor.console;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Keys;
import org.b3log.latke.http.RequestContext;
import org.b3log.latke.http.renderer.JsonRenderer;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.ioc.Singleton;
import org.b3log.latke.model.User;
import org.b3log.latke.service.LangPropsService;
import org.b3log.solo.model.Option;
import org.b3log.solo.model.UserExt;
import org.b3log.solo.processor.LocalUploadProcessor;
import org.b3log.solo.service.OptionMgmtService;
import org.b3log.solo.service.OptionQueryService;
import org.b3log.solo.service.UserMgmtService;
import org.b3log.solo.service.UserQueryService;
import org.b3log.solo.util.Solos;
import org.b3log.solo.util.Statics;
import org.b3log.solo.util.StatusCodes;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Image bed setting console request processing.
 * <p>
 * Image bed providers are described as cards. To add a new provider, append its card definition
 * in {@link #buildProviders(JSONObject)} and handle its upload logic in a dedicated processor.
 * </p>
 *
 * @author maxf
 * @since 4.5.0
 */
@Singleton
public class ImageBedConsole {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(ImageBedConsole.class);

    /**
     * Provider id: local server storage.
     */
    public static final String PROVIDER_LOCAL = "local";

    /**
     * Provider id: LianDi community OSS.
     */
    public static final String PROVIDER_LD246 = "ld246";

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
     * Language service.
     */
    @Inject
    private LangPropsService langPropsService;

    /**
     * User query service.
     */
    @Inject
    private UserQueryService userQueryService;

    /**
     * User management service.
     */
    @Inject
    private UserMgmtService userMgmtService;

    /**
     * Gets image bed settings with providers as cards.
     *
     * @param context the specified context
     */
    public void getImageBedSettings(final RequestContext context) {
        final JsonRenderer renderer = new JsonRenderer();
        context.setRenderer(renderer);
        final JSONObject ret = new JSONObject();
        renderer.setJSONObject(ret);

        try {
            final JSONObject preference = optionQueryService.getPreference();
            final String current = Solos.getImageBed();

            final JSONObject settings = new JSONObject();
            settings.put(Option.ID_C_IMAGE_BED, current);
            settings.put(Option.ID_C_LOCAL_IMAGE_PATH, null == preference ? "" : preference.optString(Option.ID_C_LOCAL_IMAGE_PATH, ""));
            settings.put(Option.ID_C_LOCAL_IMAGE_MAX_SIZE, String.valueOf(Solos.getLocalImageMaxSizeMB()));
            settings.put(Option.ID_C_LOCAL_IMAGE_PATH_RULE, Solos.getLocalImagePathRule());
            settings.put(Option.ID_C_LOCAL_IMAGE_URL_PREFIX, null == preference ? "" : preference.optString(Option.ID_C_LOCAL_IMAGE_URL_PREFIX, ""));

            final JSONObject currentUser = Solos.getCurrentUser(context);
            final String userB3Key = null == currentUser ? "" : currentUser.optString(UserExt.USER_B3_KEY, "");

            ret.put(Keys.CODE, StatusCodes.SUCC);
            ret.put("imageBed", current);
            ret.put("settings", settings);
            ret.put("providers", buildProviders(settings, userB3Key));
            ret.put("labels", buildLabels());
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Gets image bed settings failed", e);
            ret.remove("providers");
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, langPropsService.get("getFailLabel"));
        }
    }

    /**
     * Updates image bed settings or switches the current image bed.
     * <p>
     * Request JSON:
     * <ul>
     * <li>{@code action=switch, imageBed=local|ld246}</li>
     * <li>{@code action=save, localImagePath, localImageMaxSize, localImagePathRule, localImageURLPrefix}</li>
     * <li>{@code action=saveB3Key, userB3Key}</li>
     * </ul>
     * </p>
     *
     * @param context the specified context
     */
    public void updateImageBedSettings(final RequestContext context) {
        final JsonRenderer renderer = new JsonRenderer();
        context.setRenderer(renderer);
        final JSONObject ret = new JSONObject();
        renderer.setJSONObject(ret);

        try {
            final JSONObject requestJSON = context.requestJSON();
            final String action = requestJSON.optString("action", "");
            if ("switch".equals(action)) {
                switchImageBed(requestJSON, ret);
            } else if ("save".equals(action)) {
                saveLocalSettings(requestJSON, ret);
            } else if ("saveB3Key".equals(action)) {
                saveB3Key(context, requestJSON, ret);
            } else {
                fail(ret, langPropsService.get("imageBedInvalidActionLabel"));
            }
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Updates image bed settings failed", e);
            ret.put(Keys.CODE, StatusCodes.ERR);
            ret.put(Keys.MSG, langPropsService.get("updateFailLabel"));
        }
    }

    private void switchImageBed(final JSONObject requestJSON, final JSONObject ret) throws Exception {
        final String target = StringUtils.lowerCase(StringUtils.trim(requestJSON.optString("imageBed", "")));
        if (!PROVIDER_LOCAL.equals(target) && !PROVIDER_LD246.equals(target)) {
            fail(ret, langPropsService.get("imageBedUnknownProviderLabel"));
            return;
        }

        saveOption(Option.ID_C_IMAGE_BED, target);
        Statics.clear();

        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, langPropsService.get("imageBedSwitchSuccLabel"));
        ret.put("imageBed", target);
    }

    private void saveLocalSettings(final JSONObject requestJSON, final JSONObject ret) throws Exception {
        final String maxSizeRaw = StringUtils.trim(requestJSON.optString(Option.ID_C_LOCAL_IMAGE_MAX_SIZE, ""));
        final int maxSize;
        try {
            maxSize = Integer.parseInt(maxSizeRaw);
        } catch (final Exception e) {
            fail(ret, langPropsService.get("imageBedInvalidMaxSizeLabel"));
            return;
        }
        if (1 > maxSize || maxSize > Solos.MAX_LOCAL_IMAGE_SIZE_MB) {
            fail(ret, langPropsService.get("imageBedInvalidMaxSizeLabel"));
            return;
        }

        String pathRule = StringUtils.trim(requestJSON.optString(Option.ID_C_LOCAL_IMAGE_PATH_RULE, ""));
        if (StringUtils.isBlank(pathRule)) {
            pathRule = Option.DefaultPreference.DEFAULT_LOCAL_IMAGE_PATH_RULE;
        } else if (!Solos.isValidLocalImagePathRule(pathRule)) {
            fail(ret, langPropsService.get("imageBedInvalidPathRuleLabel"));
            return;
        }

        final String path = StringUtils.trim(requestJSON.optString(Option.ID_C_LOCAL_IMAGE_PATH, ""));
        if (StringUtils.isNotBlank(path)) {
            try {
                final Path dir = Paths.get(path).toAbsolutePath().normalize();
                Files.createDirectories(dir);
                if (!Files.isDirectory(dir) || !Files.isWritable(dir)) {
                    fail(ret, langPropsService.get("imageBedInvalidPathLabel"));
                    return;
                }
            } catch (final Exception e) {
                LOGGER.log(Level.WARN, "Local image path is invalid [path=" + path + "]", e);
                fail(ret, langPropsService.get("imageBedInvalidPathLabel"));
                return;
            }
        }

        final String urlPrefix = StringUtils.trim(requestJSON.optString(Option.ID_C_LOCAL_IMAGE_URL_PREFIX, ""));
        if (StringUtils.isNotBlank(urlPrefix) && !urlPrefix.startsWith("http://") && !urlPrefix.startsWith("https://")
                && !urlPrefix.startsWith("/")) {
            fail(ret, langPropsService.get("imageBedInvalidURLPrefixLabel"));
            return;
        }

        saveOption(Option.ID_C_LOCAL_IMAGE_PATH, path);
        saveOption(Option.ID_C_LOCAL_IMAGE_MAX_SIZE, String.valueOf(maxSize));
        saveOption(Option.ID_C_LOCAL_IMAGE_PATH_RULE, pathRule);
        saveOption(Option.ID_C_LOCAL_IMAGE_URL_PREFIX, urlPrefix);
        LocalUploadProcessor.resetLocalURLPathCache();
        Statics.clear();

        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, langPropsService.get("imageBedSaveSuccLabel"));
    }

    /**
     * Saves the B3 Key of the current logged-in user for the LianDi image bed.
     * <p>
     * The key is verified against LianDi before saving; an inconsistent key is rejected with the
     * error message returned by LianDi. Manual editing remains supported.
     * </p>
     *
     * @param context     the specified context
     * @param requestJSON the specified request json, for example {@code {"userB3Key": ""}}
     * @param ret         the specified response json
     * @throws Exception exception
     */
    private void saveB3Key(final RequestContext context, final JSONObject requestJSON, final JSONObject ret) throws Exception {
        final JSONObject currentUser = Solos.getCurrentUser(context);
        if (null == currentUser) {
            fail(ret, langPropsService.get("getFailLabel"));
            return;
        }

        final String userId = currentUser.optString(Keys.OBJECT_ID);
        final String userName = currentUser.optString(User.USER_NAME);
        final String oldB3Key = currentUser.optString(UserExt.USER_B3_KEY, "");
        final String newB3Key = StringUtils.trim(requestJSON.optString(UserExt.USER_B3_KEY, ""));
        if (StringUtils.isBlank(newB3Key)) {
            fail(ret, langPropsService.get("imageBedLD246B3KeyRequiredLabel"));
            return;
        }

        if (StringUtils.equals(oldB3Key, newB3Key)) {
            ret.put(Keys.CODE, StatusCodes.SUCC);
            ret.put(Keys.MSG, langPropsService.get("imageBedLD246B3KeySavedLabel"));
            return;
        }

        // 保存前自动向链滴校验 B3 Key，不一致直接拒绝并返回链滴的真实原因
        final String b3KeyErrMsg = Solos.checkLd246B3Key(userName, newB3Key);
        if (StringUtils.isNotBlank(b3KeyErrMsg)) {
            fail(ret, b3KeyErrMsg);
            return;
        }

        final JSONObject updateRequest = new JSONObject();
        updateRequest.put(Keys.OBJECT_ID, userId);
        updateRequest.put(User.USER_NAME, userName);
        updateRequest.put(User.USER_ROLE, currentUser.optString(User.USER_ROLE));
        updateRequest.put(User.USER_URL, currentUser.optString(User.USER_URL));
        updateRequest.put(UserExt.USER_AVATAR, currentUser.optString(UserExt.USER_AVATAR));
        updateRequest.put(UserExt.USER_B3_KEY, newB3Key);
        userMgmtService.updateUser(updateRequest);

        // B3 Key 参与会话令牌，更新后需重新签发 Cookie，避免当前登录态立即失效
        final JSONObject result = userQueryService.getUser(userId);
        if (null != result) {
            final JSONObject updatedUser = result.optJSONObject(User.USER);
            if (null != updatedUser) {
                Solos.login(updatedUser, context.getResponse());
            }
        }

        ret.put(Keys.CODE, StatusCodes.SUCC);
        ret.put(Keys.MSG, langPropsService.get("imageBedLD246B3KeySavedLabel"));
    }

    private void saveOption(final String optionId, final String value) throws Exception {
        final JSONObject option = new JSONObject();
        option.put(Keys.OBJECT_ID, optionId);
        option.put(Option.OPTION_CATEGORY, Option.CATEGORY_C_PREFERENCE);
        option.put(Option.OPTION_VALUE, StringUtils.defaultString(value));
        optionMgmtService.addOrUpdateOption(option);
    }

    private void fail(final JSONObject ret, final String msg) {
        ret.put(Keys.CODE, StatusCodes.ERR);
        ret.put(Keys.MSG, msg);
    }

    /**
     * Builds provider cards. Append new providers here to extend the image bed list.
     *
     * @param settings the specified current settings
     * @return provider cards
     */
    private JSONArray buildProviders(final JSONObject settings, final String userB3Key) {
        final JSONArray providers = new JSONArray();

        final JSONObject local = new JSONObject();
        local.put("id", PROVIDER_LOCAL);
        local.put("name", langPropsService.get("imageBedLocalNameLabel"));
        local.put("description", langPropsService.get("imageBedLocalDescLabel"));
        local.put("active", PROVIDER_LOCAL.equalsIgnoreCase(settings.optString(Option.ID_C_IMAGE_BED)));
        final JSONArray localFields = new JSONArray();
        localFields.put(field(Option.ID_C_LOCAL_IMAGE_PATH, langPropsService.get("imageBedFieldPathLabel"), "text",
                settings.optString(Option.ID_C_LOCAL_IMAGE_PATH), langPropsService.get("imageBedFieldPathHintLabel")));
        localFields.put(field(Option.ID_C_LOCAL_IMAGE_MAX_SIZE, langPropsService.get("imageBedFieldMaxSizeLabel"), "number",
                settings.optString(Option.ID_C_LOCAL_IMAGE_MAX_SIZE), langPropsService.get("imageBedFieldMaxSizeHintLabel")));
        localFields.put(field(Option.ID_C_LOCAL_IMAGE_PATH_RULE, langPropsService.get("imageBedFieldPathRuleLabel"), "text",
                settings.optString(Option.ID_C_LOCAL_IMAGE_PATH_RULE), langPropsService.get("imageBedFieldPathRuleHintLabel")));
        localFields.put(field(Option.ID_C_LOCAL_IMAGE_URL_PREFIX, langPropsService.get("imageBedFieldURLPrefixLabel"), "text",
                settings.optString(Option.ID_C_LOCAL_IMAGE_URL_PREFIX), langPropsService.get("imageBedFieldURLPrefixHintLabel")));
        local.put("fields", localFields);
        local.put("saveAction", "save");
        providers.put(local);

        final JSONObject ld246 = new JSONObject();
        ld246.put("id", PROVIDER_LD246);
        ld246.put("name", langPropsService.get("imageBedLD246NameLabel"));
        ld246.put("description", langPropsService.get("imageBedLD246DescLabel"));
        ld246.put("active", PROVIDER_LD246.equalsIgnoreCase(settings.optString(Option.ID_C_IMAGE_BED)));
        ld246.put("linkUrl", "https://ld246.com/settings/b3");
        ld246.put("linkLabel", langPropsService.get("imageBedLD246B3KeyLinkLabel"));
        ld246.put("saveAction", "saveB3Key");
        final JSONArray ld246Fields = new JSONArray();
        ld246Fields.put(field(UserExt.USER_B3_KEY, langPropsService.get("imageBedLD246B3KeyLabel"), "text",
                userB3Key, langPropsService.get("imageBedLD246B3KeyHintLabel")));
        ld246.put("fields", ld246Fields);
        providers.put(ld246);

        return providers;
    }

    private JSONObject field(final String name, final String label, final String type, final String value, final String hint) {
        final JSONObject ret = new JSONObject();
        ret.put("name", name);
        ret.put("label", label);
        ret.put("type", type);
        ret.put("value", StringUtils.defaultString(value));
        ret.put("hint", hint);
        return ret;
    }

    private JSONObject buildLabels() {
        final JSONObject ret = new JSONObject();
        ret.put("current", langPropsService.get("imageBedCurrentBadgeLabel"));
        ret.put("switchButton", langPropsService.get("imageBedSwitchButtonLabel"));
        ret.put("saveButton", langPropsService.get("imageBedSaveButtonLabel"));
        ret.put("switchConfirm", langPropsService.get("imageBedSwitchConfirmLabel"));
        ret.put("loading", langPropsService.get("loadingLabel"));
        ret.put("noData", langPropsService.get("noDataLabel"));
        return ret;
    }
}
