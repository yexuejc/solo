<#--

    Solo - A small and beautiful blogging system written in Java.
    Copyright (c) 2010-present, b3log.org

    Solo is licensed under Mulan PSL v2.
    You can use this software according to the terms and conditions of the Mulan PSL v2.
    You may obtain a copy of Mulan PSL v2 at:
            http://license.coscl.org.cn/MulanPSL2
    THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND, EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT, MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
    See the Mulan PSL v2 for more details.

-->
<div>
    <div id="userTable"></div>
    <div id="userPagination" class="fn__margin12 fn__right"></div>
</div>
<div class="fn__clear"></div>
<div id="userUpdate" class="fn__none form form__no-table">
    <label for="userNameUpdate">${userName1Label}</label>
    <input id="userNameUpdate" type="text" readonly/>
    <label for="userAvatarUpdate">${userAvatar1Label}</label>
    <input id="userAvatarUpdate" type="text" readonly/>
    <label for="userURLUpdate">${userURL1Label}</label>
    <input id="userURLUpdate" type="text"/>
    <div class="user-admin__actions">
        <button onclick="admin.userList.update();">${updateLabel}</button>
    </div>

    <div class="user-admin__section">
        <div class="user-admin__title">${userBindLD246TitleLabel}</div>
        <div class="user-admin__status">
            <span>${ld246BindStatusLabel}</span>
            <span id="ld246BindStatus" class="user-admin__badge user-admin__badge--off">${ld246UnboundLabel}</span>
            <span id="ld246BoundInfo" class="user-admin__bound-info"></span>
        </div>
        <p class="user-admin__hint">${ld246AuthBindHintLabel}</p>
        <div class="user-admin__actions">
            <button type="button" onclick="admin.userList.authBindLD246();">${ld246AuthBindLabel}</button>
            <button id="ld246UnbindButton" class="btn--danger" onclick="admin.userList.unbindLD246();">${unbindLD246Label}</button>
        </div>
    </div>

    <div class="user-admin__section">
        <div class="user-admin__title">${userPasswordResetTitleLabel}</div>
        <p class="user-admin__hint">${userPasswordResetHintLabel}</p>
        <label for="userResetNewPassword">${userNewPasswordLabel}</label>
        <input id="userResetNewPassword" type="password" autocomplete="new-password"/>
        <label for="userResetNewPasswordConfirm">${userNewPasswordConfirmLabel}</label>
        <input id="userResetNewPasswordConfirm" type="password" autocomplete="new-password"/>
        <div class="user-admin__actions">
            <button onclick="admin.userList.resetPassword();">${userPasswordResetButtonLabel}</button>
        </div>
    </div>
</div>
${plugins}
