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

import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Keys;
import org.b3log.latke.Latkes;
import org.b3log.latke.http.RequestContext;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.ioc.Singleton;
import org.b3log.latke.model.Role;
import org.b3log.latke.model.User;
import org.b3log.latke.util.Requests;
import org.b3log.latke.util.URLs;
import org.b3log.solo.model.UserExt;
import org.b3log.solo.service.InitService;
import org.b3log.solo.service.UserMgmtService;
import org.b3log.solo.util.Passwords;
import org.b3log.solo.util.Solos;
import org.b3log.solo.util.Statics;
import org.json.JSONObject;

import java.net.URL;

/**
 * Local username/password authentication processor.
 *
 * @author maxf
 * @since 4.5.0
 */
@Singleton
public class PasswordProcessor {

    private static final Logger LOGGER = LogManager.getLogger(PasswordProcessor.class);

    @Inject
    private InitService initService;

    @Inject
    private UserMgmtService userMgmtService;

    /**
     * Initializes Solo with a local administrator account.
     *
     * @param context the specified context
     */
    public void initLocalAdmin(final RequestContext context) {
        if (initService.isInited()) {
            context.sendError(403);
            return;
        }

        final String userName = StringUtils.trim(context.param(User.USER_NAME));
        final String password = context.param("password");
        final String passwordConfirm = context.param("passwordConfirm");
        final String referer = safeReferer(context.param("referer"));

        if (UserExt.invalidUserName(userName) || !Passwords.valid(password) || !password.equals(passwordConfirm)) {
            redirectWithError(context, "invalid", referer);
            return;
        }

        final JSONObject initReq = new JSONObject();
        initReq.put(User.USER_NAME, userName);
        initReq.put(UserExt.USER_PASSWORD_HASH, Passwords.hash(password));
        initReq.put(UserExt.USER_B3_KEY, "local:" + RandomStringUtils.randomAlphanumeric(32));
        initService.init(initReq);

        final JSONObject admin = initService.isInited() ? findUser(userName) : null;
        if (null == admin) {
            redirectWithError(context, "init", referer);
            return;
        }

        Solos.login(admin, context.getResponse());
        Statics.clear();
        context.sendRedirect(referer);
        LOGGER.log(Level.INFO, "Initialized Solo with local admin [name={}, remoteAddr={}]", userName, Requests.getRemoteAddr(context.getRequest()));
    }

    /**
     * Logs in with username and password.
     *
     * @param context the specified context
     */
    public void login(final RequestContext context) {
        final String userName = StringUtils.trim(context.param(User.USER_NAME));
        final String password = context.param("password");
        final String referer = safeReferer(context.param("referer"));

        final JSONObject user = findUser(userName);
        if (null == user || !Passwords.verify(password, user.optString(UserExt.USER_PASSWORD_HASH))) {
            LOGGER.log(Level.WARN, "Local login failed [name={}, remoteAddr={}]", userName, Requests.getRemoteAddr(context.getRequest()));
            redirectWithError(context, "login", referer);
            return;
        }

        Solos.login(user, context.getResponse());
        Statics.clear();
        context.sendRedirect(referer);
        LOGGER.log(Level.INFO, "Logged in [name={}, remoteAddr={}] with password", userName, Requests.getRemoteAddr(context.getRequest()));
    }

    /**
     * Registers a local visitor account.
     *
     * @param context the specified context
     */
    public void register(final RequestContext context) {
        if (!initService.isInited()) {
            redirectWithError(context, "register", Latkes.getServePath());
            return;
        }

        final String userName = StringUtils.trim(context.param(User.USER_NAME));
        final String password = context.param("password");
        final String passwordConfirm = context.param("passwordConfirm");
        final String referer = safeReferer(context.param("referer"));

        if (UserExt.invalidUserName(userName) || !Passwords.valid(password) || !password.equals(passwordConfirm)) {
            redirectWithError(context, "invalid", referer);
            return;
        }

        if (null != findUser(userName)) {
            redirectWithError(context, "duplicate", referer);
            return;
        }

        final JSONObject addUserReq = new JSONObject();
        addUserReq.put(User.USER_NAME, userName);
        addUserReq.put(User.USER_ROLE, Role.VISITOR_ROLE);
        addUserReq.put(UserExt.USER_PASSWORD_HASH, Passwords.hash(password));
        addUserReq.put(UserExt.USER_B3_KEY, "local:" + RandomStringUtils.randomAlphanumeric(32));
        try {
            userMgmtService.addUser(addUserReq);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Registers local user failed [name=" + userName + "]", e);
            redirectWithError(context, "register", referer);
            return;
        }

        final JSONObject user = findUser(userName);
        if (null == user) {
            redirectWithError(context, "register", referer);
            return;
        }

        Solos.login(user, context.getResponse());
        Statics.clear();
        context.sendRedirect(referer);
        LOGGER.log(Level.INFO, "Registered local user [name={}, remoteAddr={}]", userName, Requests.getRemoteAddr(context.getRequest()));
    }

    /**
     * Sets or changes the password of the current logged-in user.
     *
     * @param context the specified context
     */
    public void changePassword(final RequestContext context) {
        final JSONObject currentUser = Solos.getCurrentUser(context);
        if (null == currentUser) {
            context.sendError(401);
            return;
        }

        final JSONObject ret = Solos.newSucc();
        context.renderJSONPretty(ret);

        final JSONObject requestJSON = context.requestJSON();
        final String oldPassword = requestJSON.optString("oldPassword");
        final String newPassword = requestJSON.optString("newPassword");
        final String stored = currentUser.optString(UserExt.USER_PASSWORD_HASH);
        if (!Passwords.valid(newPassword)) {
            ret.put(Keys.CODE, -1);
            ret.put(Keys.MSG, "Invalid password (length must be 6-128)");
            return;
        }
        if (StringUtils.isNotBlank(stored) && !Passwords.verify(oldPassword, stored)) {
            ret.put(Keys.CODE, -1);
            ret.put(Keys.MSG, "Old password is incorrect");
            return;
        }

        currentUser.put(UserExt.USER_PASSWORD_HASH, Passwords.hash(newPassword));
        try {
            userMgmtService.updateUser(currentUser);
            Solos.login(currentUser, context.getResponse());
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Changes password failed", e);
            ret.put(Keys.CODE, -1);
            ret.put(Keys.MSG, "Changes password failed");
        }
    }

    private JSONObject findUser(final String userName) {
        try {
            return org.b3log.latke.ioc.BeanManager.getInstance().
                    getReference(org.b3log.solo.repository.UserRepository.class).getByUserName(userName);
        } catch (final Exception e) {
            LOGGER.log(Level.ERROR, "Gets user [name=" + userName + "] failed", e);
            return null;
        }
    }

    private void redirectWithError(final RequestContext context, final String error, final String referer) {
        context.sendRedirect(Latkes.getServePath() + "/start?error=" + URLs.encode(error) + "&referer=" + URLs.encode(referer));
    }

    private String safeReferer(final String referer) {
        if (StringUtils.isNotBlank(referer)) {
            String decoded = referer;
            try {
                decoded = java.net.URLDecoder.decode(referer, "UTF-8");
            } catch (final Exception ignored) {
            }
            if (isInternalLink(decoded)) {
                return decoded;
            }
        }
        return Latkes.getServePath();
    }

    private boolean isInternalLink(final String link) {
        try {
            final URL url = new URL(link);
            final URL serveURL = new URL(Latkes.getServePath());
            return StringUtils.equals(url.getProtocol(), serveURL.getProtocol())
                    && StringUtils.equals(url.getHost(), serveURL.getHost())
                    && url.getPort() == serveURL.getPort();
        } catch (final Exception e) {
            return false;
        }
    }
}
