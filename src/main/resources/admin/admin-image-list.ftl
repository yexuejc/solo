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
<div class="image-list" id="imageList">
    <div class="image-list__toolbar">
        <span class="image-list__bed" id="imageListBed"></span>
        <button type="button" id="imageListUploadBtn" onclick="admin.imageList.pickUpload()">${imageListUploadLabel}</button>
        <input type="file" id="imageListUploadInput" accept="image/*" multiple="multiple" style="display:none" onchange="admin.imageList.uploadFiles(this.files)"/>
        <button type="button" onclick="admin.imageList.getImages()">${imageListRefreshLabel}</button>
        <button type="button" onclick="admin.imageList.checkUsage()">${imageListCheckUsageLabel}</button>
        <button type="button" onclick="admin.imageList.openFixDialog()">${imageListFixLabel}</button>
        <button type="button" id="imageListSwitchLocalBtn" onclick="admin.imageList.switchAll('local')">${imageListSwitchToLocalLabel}</button>
        <button type="button" id="imageListSwitchCloudBtn" onclick="admin.imageList.switchAll('ld246')">${imageListSwitchToCloudLabel}</button>
        <button type="button" id="imageListSwitchOtherBtn" style="display:none" onclick="admin.imageList.switchAll('other')">${imageListSwitchToOtherLabel}</button>
    </div>
    <div class="image-list__task" id="imageListTaskStatus" style="display:none"></div>
    <div class="image-list__filters">
        <label class="image-list__filter">${imageListFilterBedLabel}
            <select id="imageListFilterBed" onchange="admin.imageList.applyFilters()">
                <option value="">${imageListFilterAllLabel}</option>
                <option value="local">${imageListSwitchLocalLabel}</option>
                <option value="ld246">${imageListSwitchCloudLabel}</option>
            </select>
        </label>
        <label class="image-list__filter">${imageListFilterStatusLabel}
            <select id="imageListFilterStatus" onchange="admin.imageList.applyFilters()">
                <option value="">${imageListFilterAllLabel}</option>
                <option value="used">${imageListUsedLabel}</option>
                <option value="unused">${imageListUnusedLabel}</option>
                <option value="local_only">${imageListOnlyLocalLabel}</option>
                <option value="cloud_only">${imageListOnlyCloudLabel}</option>
            </select>
        </label>
        <label class="image-list__filter">${imageListFilterArticleIdLabel}
            <input type="text" id="imageListFilterArticleId" placeholder="${imageListFilterArticleIdPlaceholder}"/>
        </label>
        <label class="image-list__filter">${imageListSortLabel}
            <select id="imageListFilterSort" onchange="admin.imageList.applyFilters()">
                <option value="id_desc">${imageListSortIdDescLabel}</option>
                <option value="id_asc">${imageListSortIdAscLabel}</option>
                <option value="uploadTime_desc">${imageListSortUploadTimeDescLabel}</option>
                <option value="uploadTime_asc">${imageListSortUploadTimeAscLabel}</option>
            </select>
        </label>
        <button type="button" onclick="admin.imageList.applyFilters()">${imageListSearchLabel}</button>
        <button type="button" onclick="admin.imageList.resetFilters()">${imageListResetLabel}</button>
    </div>
    <p class="image-list__hint">${imageListHintLabel}</p>
    <div class="image-list__table-wrap">
        <table class="image-list__table">
            <thead>
            <tr>
                <th>ID</th>
                <th>${imageListPreviewLabel}</th>
                <th>${imageListLocalURLLabel}</th>
                <th>${imageListCloudURLsLabel}</th>
                <th>${imageListArticleLabel}</th>
                <th>${imageListArticleIdLabel}</th>
                <th>${imageListStatusLabel}</th>
                <th>${imageListUsedURLLabel}</th>
                <th>${imageListUploadTimeLabel}</th>
                <th>${imageListRemarkLabel}</th>
                <th>${imageListActionsLabel}</th>
            </tr>
            </thead>
            <tbody id="imageListBody">
            <tr><td colspan="11">${loadingLabel}</td></tr>
            </tbody>
        </table>
    </div>
    <div class="image-list__pagination" id="imageListPagination"></div>
</div>
