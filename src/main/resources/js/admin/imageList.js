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
/**
 * Image management for admin.
 *
 * @author maxf
 */
function imageListEscapeHtml (str) {
  return String(null == str ? '' : str).
    replace(/&/g, '&amp;').
    replace(/</g, '&lt;').
    replace(/>/g, '&gt;').
    replace(/"/g, '&quot;').
    replace(/'/g, '&#39;')
}

function imageListUrlLink (url) {
  if (!url) {
    return ''
  }
  return '<a class="image-list__link" href="' + imageListEscapeHtml(url) + '" target="_blank" rel="noopener noreferrer" title="' +
    imageListEscapeHtml(url) + '">' + imageListEscapeHtml(url) + '</a>'
}

function imageListCloudTag (tag) {
  var label = String(null == tag ? '' : tag).trim()
  if (!label || /\.(png|jpe?g|gif|webp|bmp|ico|avif)$/i.test(label)) {
    return '链滴'
  }
  return label
}

function imageListTagClass (tag) {
  if ('链滴' === tag || '链滴图床' === tag) {
    return 'image-list__tag--ld246'
  }
  var sum = 0
  for (var i = 0; i < tag.length; i++) {
    sum += tag.charCodeAt(i)
  }
  return 'image-list__tag--c' + (sum % 6)
}

function imageListBedTypeLabel (value) {
  if ('local' === value) {
    return Label.imageListSwitchLocalLabel || '本地图床'
  }
  if ('ld246' === value) {
    return Label.imageListSwitchCloudLabel || '链滴图床'
  }
  if ('other' === value) {
    return Label.imageListOtherBedLabel || '其他'
  }
  var raw = String(value || '')
  if (0 === raw.indexOf('cloud:')) {
    return raw.substring(6)
  }
  return raw
}

function imageListNormalizeDomain (raw) {
  var s = String(null == raw ? '' : raw).trim().toLowerCase()
  if (!s) {
    return ''
  }
  var wildcard = false
  if (0 === s.indexOf('*.')) {
    wildcard = true
    s = s.substring(2)
  }
  s = s.replace(/^[a-z][a-z0-9+.-]*:\/\//, '')
  var slash = s.indexOf('/')
  if (slash >= 0) {
    s = s.substring(0, slash)
  }
  var q = s.indexOf('?')
  if (q >= 0) {
    s = s.substring(0, q)
  }
  var h = s.indexOf('#')
  if (h >= 0) {
    s = s.substring(0, h)
  }
  var at = s.lastIndexOf('@')
  if (at >= 0) {
    s = s.substring(at + 1)
  }
  if (0 !== s.indexOf('[')) {
    var colon = s.indexOf(':')
    if (colon >= 0) {
      s = s.substring(0, colon)
    }
  }
  s = s.replace(/\.+$/, '')
  if (!s) {
    return ''
  }
  return wildcard ? '*.' + s : s
}

admin.imageList = {
  images: [],
  page: 1,
  pageSize: 20,
  total: 0,
  pageCount: 1,
  bedTypes: [],
  domains: {
    local: [],
    ld246: [],
  },
  defaultLocalDomain: '',
  fixDraft: null,
  tasks: [],
  taskTimer: null,
  taskStates: {},
  isTaskRunning: false,
  pendingTaskIds: {},
  notifiedTaskIds: {},
  filters: {
    imageBed: '',
    status: '',
    articleId: '',
    sort: 'id_desc',
  },
  previewX: 0,
  previewY: 0,
  init: function () {
    try {
      var flash = sessionStorage.getItem('imageListFlash')
      if (flash) {
        sessionStorage.removeItem('imageListFlash')
        $('#tipMsg').text(flash)
      }
    } catch (e) {
    }
    this.bindPreviewEvents()
    $('#imageListFilterArticleId').off('.imageListFilter').on('keypress.imageListFilter', function (e) {
      if (13 === e.keyCode) {
        admin.imageList.applyFilters()
      }
    })
    this.getImages()
    this.loadTasks()
  },
  applyFilters: function () {
    this.filters = {
      imageBed: $('#imageListFilterBed').val() || '',
      status: $('#imageListFilterStatus').val() || '',
      articleId: String($('#imageListFilterArticleId').val() || '').trim(),
      sort: $('#imageListFilterSort').val() || 'id_desc',
    }
    this.getImages(1)
  },
  resetFilters: function () {
    $('#imageListFilterBed').val('')
    $('#imageListFilterStatus').val('')
    $('#imageListFilterArticleId').val('')
    $('#imageListFilterSort').val('id_desc')
    this.filters = {
      imageBed: '',
      status: '',
      articleId: '',
      sort: 'id_desc',
    }
    this.getImages(1)
  },
  bindPreviewEvents: function () {
    var that = this
    $(document).off('.imageListPreview')
    $(document).on('mouseenter.imageListPreview', '.image-list__thumb', function (e) {
      that.previewX = e.clientX
      that.previewY = e.clientY
      that.showPreview(this.getAttribute('src') || this.src)
      that.positionPreview()
    }).on('mousemove.imageListPreview', '.image-list__thumb', function (e) {
      that.previewX = e.clientX
      that.previewY = e.clientY
      that.positionPreview()
    }).on('mouseleave.imageListPreview', '.image-list__thumb', function () {
      that.hidePreview()
    })
    $(window).off('scroll.imageListPreview').on('scroll.imageListPreview', function () {
      that.hidePreview()
    })
  },
  showPreview: function (url) {
    if (!url) {
      return
    }
    var preview = $('#imageListHoverPreview')
    if (!preview.length) {
      preview = $('<div class="image-list__hover-preview" id="imageListHoverPreview" aria-hidden="true"><img alt=""/></div>').appendTo('body')
    }
    var img = preview.find('img')[0]
    img.onload = function () {
      if ('none' !== $('#imageListHoverPreview').css('display')) {
        admin.imageList.positionPreview()
      }
    }
    img.onerror = function () {
      admin.imageList.hidePreview()
    }
    if (img.getAttribute('src') !== url) {
      img.src = url
    }
    preview.show()
    this.positionPreview()
  },
  positionPreview: function () {
    var preview = $('#imageListHoverPreview')
    if (!preview.length || 'none' === preview.css('display')) {
      return
    }
    var x = this.previewX || 0
    var y = this.previewY || 0
    var w = preview.outerWidth() || 0
    var h = preview.outerHeight() || 0
    var vw = $(window).width()
    var vh = $(window).height()
    var left = x + 16
    if (left + w > vw - 8) {
      left = x - w - 16
    }
    if (left < 8) {
      left = 8
    }
    var top = y + 16
    if (top + h > vh - 8) {
      top = y - h - 16
    }
    if (top < 8) {
      top = 8
    }
    preview.css({'left': left + 'px', 'top': top + 'px'})
  },
  hidePreview: function () {
    $('#imageListHoverPreview').hide()
  },
  pickUpload: function () {
    var input = $('#imageListUploadInput')
    input.val('')
    input.trigger('click')
  },
  uploadFiles: function (files) {
    if (!files || !files.length) {
      return
    }
    var that = this
    var formData = new FormData()
    for (var i = 0; i < files.length; i++) {
      formData.append('file', files[i], files[i].name)
    }
    var btn = $('#imageListUploadBtn')
    btn.prop('disabled', true).text(Label.loadingLabel || '加载中...')
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-list/upload',
      type: 'POST',
      cache: false,
      data: formData,
      processData: false,
      contentType: false,
      success: function (result) {
        btn.prop('disabled', false).text(Label.imageListUploadLabel || '上传图片')
        $('#loadMsg').text('')
        if (0 !== result.code) {
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg || Label.getFailLabel))
          that.getImages()
          return
        }
        var bedName = 'ld246' === result.imageBed ?
          (Label.imageListSwitchCloudLabel || '链滴图床') : (Label.imageListSwitchLocalLabel || '本地图床')
        var msg = '已上传 ' + (result.uploaded || 0) + ' 张图片到' + bedName
        if (result.failed) {
          msg += '，失败 ' + result.failed + ' 张'
          if (result.errors && result.errors.length) {
            msg += '：' + result.errors.join('；')
          }
        }
        $('#tipMsg').text(msg)
        that.getImages(1)
      },
      error: function () {
        btn.prop('disabled', false).text(Label.imageListUploadLabel || '上传图片')
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
        that.getImages()
      },
    })
  },
  getImages: function (page) {
    var that = this
    if (undefined !== page && null !== page) {
      var parsed = parseInt(page, 10)
      if (!isNaN(parsed) && parsed > 0) {
        this.page = parsed
      }
    }
    if (!this.page) {
      this.page = 1
    }
    if (!this.pageSize) {
      this.pageSize = 20
    }
    this.hidePreview()
    var filters = this.filters || {}
    var query = '?page=' + this.page + '&pageSize=' + this.pageSize +
      '&imageBed=' + encodeURIComponent(filters.imageBed || '') +
      '&status=' + encodeURIComponent(filters.status || '') +
      '&articleId=' + encodeURIComponent(filters.articleId || '') +
      '&sort=' + encodeURIComponent(filters.sort || 'id_desc')
    $.ajax({
      url: Label.servePath + '/console/image-list' + query,
      type: 'GET',
      cache: false,
      success: function (result) {
        if (0 !== result.code) {
          $('#tipMsg').text(result.msg || Label.getFailLabel)
          return
        }
        that.images = result.images || []
        that.page = result.page || 1
        that.pageSize = result.pageSize || that.pageSize
        that.total = result.total || 0
        that.pageCount = result.pageCount || 1
        if (result.imageBedDomains) {
          that.domains = result.imageBedDomains
        }
        if (result.defaultLocalDomain) {
          that.defaultLocalDomain = result.defaultLocalDomain
        }
        that.bedTypes = result.bedTypes || []
        that.renderBedFilter()
        that.updateSwitchButtons(that.isTaskRunning)
        $('#imageListBed').text((Label.imageListCurrentBedLabel || '当前图床：') +
          ('ld246' === result.imageBed ? '链滴图床' : '本地图床'))
        that.render()
        that.renderPagination()
      },
      error: function () {
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  renderBedFilter: function () {
    var select = $('#imageListFilterBed')
    if (!select.length) {
      return
    }
    var current = this.filters.imageBed || ''
    var types = this.bedTypes || []
    var html = '<option value="">' + imageListEscapeHtml(Label.imageListFilterAllLabel || '全部') + '</option>'
    var found = false
    for (var i = 0; i < types.length; i++) {
      var value = types[i].value || ''
      if (!value) {
        continue
      }
      if (value === current) {
        found = true
      }
      html += '<option value="' + imageListEscapeHtml(value) + '">' +
        imageListEscapeHtml(imageListBedTypeLabel(value)) + '</option>'
    }
    select.html(html)
    if (found && current) {
      select.val(current)
    } else {
      select.val('')
      this.filters.imageBed = ''
    }
  },
  goPage: function (page) {
    var target = parseInt(page, 10)
    if (isNaN(target) || target < 1 || target > this.pageCount || target === this.page) {
      return
    }
    this.getImages(target)
  },
  changePageSize: function (size) {
    this.pageSize = parseInt(size, 10) || 20
    this.getImages(1)
  },
  renderPagination: function () {
    var total = this.total || 0
    var page = this.page || 1
    var pageCount = Math.max(1, Math.ceil(total / (this.pageSize || 20)))
    var info = (Label.imageListPageInfoLabel || '共 {total} 张，第 {page} / {pageCount} 页').
      replace('{total}', total).
      replace('{page}', page).
      replace('{pageCount}', pageCount)
    var html = '<span class="image-list__pagination-info">' + imageListEscapeHtml(info) + '</span>'
    html += '<select class="image-list__page-size" onchange="admin.imageList.changePageSize(this.value)">'
    var sizes = [10, 20, 50, 100]
    for (var s = 0; s < sizes.length; s++) {
      html += '<option value="' + sizes[s] + '"' + (sizes[s] === this.pageSize ? ' selected' : '') + '>' + sizes[s] + '</option>'
    }
    html += '</select>'
    html += '<button type="button" class="image-list__page-btn" onclick="admin.imageList.goPage(' + (page - 1) + ')"' +
      (page <= 1 ? ' disabled' : '') + '>' + imageListEscapeHtml(Label.imageListPrevPageLabel || '上一页') + '</button>'
    var start = Math.max(1, page - 2)
    var end = Math.min(pageCount, page + 2)
    if (start > 1) {
      html += '<button type="button" class="image-list__page-btn image-list__page-btn--num" onclick="admin.imageList.goPage(1)">1</button>'
      if (start > 2) {
        html += '<span class="image-list__page-ellipsis">...</span>'
      }
    }
    for (var p = start; p <= end; p++) {
      html += '<button type="button" class="image-list__page-btn image-list__page-btn--num' +
        (p === page ? ' image-list__page-btn--active' : '') +
        '" onclick="admin.imageList.goPage(' + p + ')">' + p + '</button>'
    }
    if (end < pageCount) {
      if (end < pageCount - 1) {
        html += '<span class="image-list__page-ellipsis">...</span>'
      }
      html += '<button type="button" class="image-list__page-btn image-list__page-btn--num" onclick="admin.imageList.goPage(' + pageCount + ')">' + pageCount + '</button>'
    }
    html += '<button type="button" class="image-list__page-btn" onclick="admin.imageList.goPage(' + (page + 1) + ')"' +
      (page >= pageCount ? ' disabled' : '') + '>' + imageListEscapeHtml(Label.imageListNextPageLabel || '下一页') + '</button>'
    $('#imageListPagination').html(html)
  },
  render: function () {
    var images = this.images
    var html = ''
    if (!images.length) {
      html = '<tr><td colspan="11">' + imageListEscapeHtml(Label.imageListEmptyLabel || Label.noDataLabel) + '</td></tr>'
    }
    for (var i = 0; i < images.length; i++) {
      var img = images[i]
      var localURL = img.localURL || ''
      var cloudURLs = img.cloudURLs || ''
      var articleId = img.articleId || ''
      var onlyLocal = !!localURL && !cloudURLs
      var onlyCloud = !localURL && !!cloudURLs
      var preview = localURL ? localURL : (cloudURLs.split('\n')[0].split('|').pop())

      html += '<tr data-oid="' + imageListEscapeHtml(img.oId) + '">'
      html += '<td>' + imageListEscapeHtml(img.id) + '</td>'
      html += '<td><img class="image-list__thumb" src="' + imageListEscapeHtml(preview) + '" alt=""/></td>'
      html += '<td class="image-list__url">' + imageListUrlLink(localURL) + '</td>'

      html += '<td class="image-list__url">'
      var lines = cloudURLs.split('\n')
      for (var j = 0; j < lines.length; j++) {
        var line = lines[j].trim()
        if (!line) {
          continue
        }
        var sep = line.indexOf('|')
        var tag = imageListCloudTag(sep >= 0 ? line.substring(0, sep) : '')
        var url = sep >= 0 ? line.substring(sep + 1) : line
        html += '<div class="image-list__cloud-entry"><span class="image-list__tag ' + imageListTagClass(tag) + '">' +
          imageListEscapeHtml(tag) + '</span>' + imageListUrlLink(url) + '</div>'
      }
      html += '</td>'

      var articleHtml = ''
      if (articleId) {
        var articles = img.articles && img.articles.length ? img.articles : [{
          oId: articleId,
          title: img.articleTitle || articleId,
          permalink: img.articlePermalink,
          draft: img.articleDraft,
        }]
        var articleParts = []
        for (var a = 0; a < articles.length; a++) {
          var art = articles[a]
          var artTitle = art.title || art.oId || ''
          var one = ''
          if (art.permalink) {
            one = '<a class="image-list__article-link" href="' +
              imageListEscapeHtml(Label.servePath + art.permalink) +
              '" target="_blank" rel="noopener noreferrer" title="' + imageListEscapeHtml(artTitle) + '">' +
              imageListEscapeHtml(artTitle) + '</a>'
          } else {
            one = imageListEscapeHtml(artTitle)
          }
          if (art.draft) {
            one += '<span class="image-list__draft-tag">' +
              imageListEscapeHtml(Label.imageListDraftLabel || '草稿') + '</span>'
          }
          articleParts.push(one)
        }
        articleHtml = articleParts.join('<span class="image-list__article-sep">、</span>')
      }
      html += '<td class="image-list__article">' + articleHtml + '</td>'
      html += '<td class="image-list__article-id">' + imageListEscapeHtml(articleId) + '</td>'
      html += '<td><span class="image-list__status ' + (img.used ? 'image-list__status--used' : 'image-list__status--unused') + '">' +
        imageListEscapeHtml(img.used ? (Label.imageListUsedLabel || '使用中') : (Label.imageListUnusedLabel || '未使用')) + '</span></td>'
      html += '<td class="image-list__url">' + imageListUrlLink(img.usedURL || '') + '</td>'
      html += '<td>' + (img.uploadTime ? imageListEscapeHtml(new Date(img.uploadTime).toLocaleString()) : '') + '</td>'
      html += '<td class="image-list__remark"><a href="javascript:admin.imageList.editRemark(\'' +
        imageListEscapeHtml(img.oId) + '\')">' + (img.remark ? imageListEscapeHtml(img.remark) :
          (Label.imageListEditRemarkLabel || '编辑')) + '</a></td>'

      html += '<td class="image-list__actions">'
      if (localURL || cloudURLs) {
        html += '<button type="button" onclick="admin.imageList.openSwitchDialog(\'' + imageListEscapeHtml(img.oId) +
          '\')">' + imageListEscapeHtml(Label.imageListSwitchLabel || '切换图床') + '</button>'
      }
      if (onlyLocal) {
        html += '<button type="button" onclick="admin.imageList.action(\'' + imageListEscapeHtml(img.oId) +
          '\', \'uploadCloud\')">' + imageListEscapeHtml(Label.imageListUploadCloudLabel || '上传到云图床') + '</button>'
      }
      if (onlyCloud) {
        html += '<button type="button" onclick="admin.imageList.action(\'' + imageListEscapeHtml(img.oId) +
          '\', \'downloadLocal\')">' + imageListEscapeHtml(Label.imageListDownloadLocalLabel || '下载到本地图床') + '</button>'
      }
      if (!articleId) {
        html += '<button type="button" class="btn--danger" onclick="admin.imageList.action(\'' + imageListEscapeHtml(img.oId) +
          '\', \'delete\')">' + imageListEscapeHtml(Label.deleteLabel || '删除') + '</button>'
      }
      html += '</td></tr>'
    }
    $('#imageListBody').html(html)
  },
  action: function (oId, action) {
    if ('delete' === action && !confirm(Label.imageListDeleteConfirmLabel || '确定删除这条图片记录吗？')) {
      return
    }
    var that = this
    $('#loadMsg').text(Label.loadingLabel)
    var payload = {'action': action, 'oId': oId}
    $.ajax({
      url: Label.servePath + '/console/image-list',
      type: 'PUT',
      cache: false,
      data: JSON.stringify(payload),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 !== result.code) {
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg || Label.getFailLabel))
          return
        }
        $('#tipMsg').text(result.msg || (result.cloudURL || result.localURL || Label.updateSuccLabel || '操作成功'))
        that.getImages()
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  editRemark: function (oId) {
    var current = ''
    for (var i = 0; i < this.images.length; i++) {
      if (this.images[i].oId === oId) {
        current = this.images[i].remark || ''
        break
      }
    }
    var remark = prompt(Label.imageListRemarkLabel || '备注', current)
    if (null === remark) {
      return
    }
    var that = this
    $.ajax({
      url: Label.servePath + '/console/image-list',
      type: 'PUT',
      cache: false,
      data: JSON.stringify({'action': 'remark', 'oId': oId, 'remark': remark}),
      success: function (result) {
        if (0 !== result.code) {
          $('#tipMsg').text(result.msg || Label.getFailLabel)
          return
        }
        $('#tipMsg').text(result.msg || Label.updateSuccLabel || '备注已保存')
        that.getImages()
      },
    })
  },
  checkUsage: function () {
    var that = this
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-list',
      type: 'PUT',
      cache: false,
      data: JSON.stringify({'action': 'checkUsage'}),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 !== result.code) {
          $('#tipMsg').text(result.msg || Label.getFailLabel)
          return
        }
        $('#tipMsg').text('已检查 ' + result.articles + ' 篇文章、' + result.total + ' 张图片：使用中 ' +
          result.used + ' 张，未使用 ' + result.unused + ' 张')
        that.getImages()
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  fixDomainChipsHtml: function (bed) {
    var list = (this.fixDraft && this.fixDraft[bed]) ? this.fixDraft[bed] : []
    if (!list.length) {
      return '<span class="image-list-domain-empty">—</span>'
    }
    var html = ''
    for (var i = 0; i < list.length; i++) {
      html += '<span class="image-list-domain-tag"><span>' + imageListEscapeHtml(list[i]) + '</span>' +
        '<button type="button" title="删除" onclick="admin.imageList.removeFixDomain(\'' + bed + '\',' + i + ')">&times;</button></span>'
    }
    return html
  },
  fixDomainRowHtml: function (bed, labelKey, defaultLabel) {
    return '<div class="image-list-modal__row">' +
      '<div class="image-list-modal__label">' + imageListEscapeHtml(Label[labelKey] || defaultLabel) + '</div>' +
      '<div class="image-list-domain-tags">' + this.fixDomainChipsHtml(bed) + '</div>' +
      '<div class="image-list-domain-add">' +
      '<input type="text" id="imageListFixInput_' + bed + '" placeholder="' +
      imageListEscapeHtml(Label.imageListFixDomainPlaceholderLabel || '') +
      '" onkeydown="if(event.keyCode===13){admin.imageList.addFixDomain(\'' + bed + '\');return false;}"/>' +
      '<button type="button" onclick="admin.imageList.addFixDomain(\'' + bed + '\')">' +
      imageListEscapeHtml(Label.imageListFixAddDomainLabel || '添加') + '</button>' +
      '</div></div>'
  },
  openFixDialog: function () {
    var domains = this.domains || {}
    var local = (domains.local || []).slice()
    if (!local.length) {
      var defaultDomain = this.defaultLocalDomain || window.location.hostname || ''
      if (defaultDomain) {
        local.push(defaultDomain)
      }
    }
    var ld246 = (domains.ld246 || []).slice()
    if (!ld246.length) {
      ld246.push('b3logfile.com')
    }
    this.fixDraft = {
      local: local,
      ld246: ld246,
    }
    this.renderFixModal()
  },
  renderFixModal: function () {
    this.closeFixDialog()
    var html = '<div class="image-list-modal__mask" id="imageListFixModal">' +
      '<div class="image-list-modal image-list-modal--fix" role="dialog" aria-modal="true" aria-label="' +
      imageListEscapeHtml(Label.imageListFixTitleLabel || '一键修正图床分类') + '">' +
      '<div class="image-list-modal__title">' +
      imageListEscapeHtml(Label.imageListFixTitleLabel || '一键修正图床分类') + '</div>' +
      this.fixDomainRowHtml('local', 'imageListFixLocalDomainsLabel', '本地图床域名') +
      this.fixDomainRowHtml('ld246', 'imageListFixCloudDomainsLabel', '链滴图床域名') +
      '<p class="image-list-modal__tip">' +
      imageListEscapeHtml(Label.imageListFixTipLabel || '按域名重新归类图片：匹配本地域名归为本地图床，匹配链滴域名归为链滴图床，未匹配的归为「其他」（云图床）。') +
      '</p>' +
      '<div class="image-list-modal__actions">' +
      '<button type="button" onclick="admin.imageList.confirmFixDialog()">' +
      imageListEscapeHtml(Label.imageListFixConfirmLabel || '开始修正') + '</button>' +
      '<button type="button" onclick="admin.imageList.closeFixDialog()">' +
      imageListEscapeHtml(Label.imageListFixCancelLabel || '取消') + '</button>' +
      '</div></div></div>'
    $('body').append(html)
    $('#imageListFixModal').on('click', function (e) {
      if (e.target === this) {
        admin.imageList.closeFixDialog()
      }
    })
  },
  closeFixDialog: function () {
    $('#imageListFixModal').remove()
  },
  addFixDomain: function (bed) {
    if (!this.fixDraft) {
      return
    }
    var input = $('#imageListFixInput_' + bed)
    var domain = imageListNormalizeDomain(input.val())
    if (!domain) {
      input.focus()
      return
    }
    var list = this.fixDraft[bed] || []
    var exists = false
    for (var i = 0; i < list.length; i++) {
      if (list[i] === domain) {
        exists = true
        break
      }
    }
    if (!exists) {
      list.push(domain)
    }
    this.fixDraft[bed] = list
    this.renderFixModal()
  },
  removeFixDomain: function (bed, index) {
    if (!this.fixDraft) {
      return
    }
    var list = this.fixDraft[bed] || []
    if (index >= 0 && index < list.length) {
      list.splice(index, 1)
    }
    this.fixDraft[bed] = list
    this.renderFixModal()
  },
  confirmFixDialog: function () {
    if (!this.fixDraft) {
      return
    }
    var local = (this.fixDraft.local || []).slice()
    var ld246 = (this.fixDraft.ld246 || []).slice()
    if (!local.length) {
      $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(
        Label.imageListFixNoDomainLabel || '请至少填写一个本地图床域名'))
      return
    }
    var that = this
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-list',
      type: 'PUT',
      cache: false,
      data: JSON.stringify({
        'action': 'fixImages',
        'domains': {
          'local': local,
          'ld246': ld246,
        },
      }),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 !== result.code) {
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg || Label.getFailLabel))
          return
        }
        that.closeFixDialog()
        if (result.domains) {
          that.domains = result.domains
        }
        var msg = (Label.imageListFixResultLabel ||
          '修正完成：共 {total} 条，修改 {changed} 条（本地 URL {local}，链滴 URL {ld246}，其他 URL {other}）').
          replace('{total}', result.total || 0).
          replace('{changed}', result.changed || 0).
          replace('{local}', result.localURLs || 0).
          replace('{ld246}', result.ld246URLs || 0).
          replace('{other}', result.otherURLs || 0)
        $('#tipMsg').text(msg)
        that.getImages()
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  taskTitle: function (task) {
    if ('local' === task.target) {
      return Label.imageListSwitchToLocalLabel || '一键切换到本地图床'
    }
    if ('other' === task.target) {
      return Label.imageListSwitchToOtherLabel || '一键切换到其他图床'
    }
    return Label.imageListSwitchToCloudLabel || '一键切换到链滴图床'
  },
  buildTaskSummary: function (task) {
    var text = Label.imageListTaskSummaryLabel || '处理 {processed} 张，跳过 {skipped} 张，失败 {failed} 张'
    return text.replace('{processed}', task.processed || 0).
      replace('{skipped}', task.skipped || 0).
      replace('{failed}', task.failed || 0)
  },
  loadTasks: function () {
    var that = this
    $.ajax({
      url: Label.servePath + '/console/image-list/tasks',
      type: 'GET',
      cache: false,
      success: function (result) {
        if (!result || 0 !== result.code) {
          return
        }
        that.handleTasks(result.tasks || [])
      },
    })
  },
  handleTasks: function (tasks) {
    var that = this
    var states = this.taskStates || {}
    var nowRunning = false
    for (var i = 0; i < tasks.length; i++) {
      var task = tasks[i]
      var id = task.id || ''
      if (!id) {
        continue
      }
      var prev = states[id]
      var isRunning = 'running' === task.status
      if (isRunning) {
        nowRunning = true
      }
      var shouldNotify = false
      if (!isRunning && !this.notifiedTaskIds[id]) {
        if ('running' === prev || this.pendingTaskIds[id]) {
          shouldNotify = true
          this.notifiedTaskIds[id] = true
          delete this.pendingTaskIds[id]
        }
      }
      states[id] = task.status || ''
      if (shouldNotify) {
        if ('success' === task.status) {
          $('#tipMsg').text(task.message || this.buildTaskSummary(task))
        } else {
          var errMsg = task.message || Label.getFailLabel || '失败'
          if (task.errors && task.errors.length) {
            errMsg += '：' + task.errors[0]
          }
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(errMsg))
        }
        that.getImages()
      }
    }
    this.taskStates = states
    this.tasks = tasks
    this.renderTaskStatus()
    if (nowRunning) {
      if (!this.taskTimer) {
        this.taskTimer = setInterval(function () {
          that.loadTasks()
        }, 1000)
      }
    } else if (this.taskTimer) {
      clearInterval(this.taskTimer)
      this.taskTimer = null
    }
  },
  hasOtherBed: function () {
    var types = this.bedTypes || []
    for (var i = 0; i < types.length; i++) {
      if ('other' === types[i].value && (types[i].count || 0) > 0) {
        return true
      }
    }
    return false
  },
  imageHasOtherBed: function (img) {
    var lines = String((img && img.cloudURLs) || '').split('\n')
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim()
      if (!line) {
        continue
      }
      var sep = line.indexOf('|')
      if (sep < 0) {
        continue
      }
      if ('其他' === imageListCloudTag(line.substring(0, sep))) {
        return true
      }
    }
    return false
  },
  updateSwitchButtons: function (running) {
    var hasOther = this.hasOtherBed()
    $('#imageListSwitchOtherBtn').toggle(hasOther)
    $('#imageListSwitchLocalBtn, #imageListSwitchCloudBtn, #imageListSwitchOtherBtn').prop('disabled', !!running)
  },
  renderTaskStatus: function () {
    var box = $('#imageListTaskStatus')
    if (!box.length) {
      return
    }
    var tasks = this.tasks || []
    if (!tasks.length) {
      box.hide().empty()
      this.isTaskRunning = false
      this.updateSwitchButtons(false)
      return
    }
    var task = tasks[0]
    var runningAny = false
    for (var i = 0; i < tasks.length; i++) {
      if ('running' === tasks[i].status) {
        task = tasks[i]
      }
      if ('running' === tasks[i].status) {
        runningAny = true
      }
    }
    var statusText = Label.imageListTaskFailedLabel || '失败'
    if ('running' === task.status) {
      statusText = Label.imageListTaskRunningLabel || '运行中'
    } else if ('success' === task.status) {
      statusText = Label.imageListTaskSuccessLabel || '已完成'
    }
    var detail = task.message || this.buildTaskSummary(task)
    if ('running' === task.status && !task.message) {
      detail = this.buildTaskSummary(task)
    }
    var html = '<span class="image-list__task-label">' + imageListEscapeHtml(Label.imageListTaskStatusLabel || '异步任务') + '：</span>' +
      '<span class="image-list__task-title">' + imageListEscapeHtml(this.taskTitle(task)) + '</span>' +
      '<span class="image-list__task-state image-list__task-state--' + imageListEscapeHtml(task.status || '') + '">' +
      imageListEscapeHtml(statusText) + '</span>' +
      '<span class="image-list__task-detail">' + imageListEscapeHtml(detail) + '</span>'
    box.html(html).show()
    this.isTaskRunning = runningAny
    this.updateSwitchButtons(runningAny)
  },
  switchTargetBed: function (img) {
    var localURL = img.localURL || ''
    var cloudURLs = img.cloudURLs || ''
    var usedURL = img.usedURL || ''
    var lines = cloudURLs ? cloudURLs.split('\n') : []
    var currentBed = ''
    if (usedURL && localURL && usedURL === localURL) {
      currentBed = 'local'
    }
    if (!currentBed && usedURL) {
      for (var i = 0; i < lines.length; i++) {
        var sep = lines[i].indexOf('|')
        var label = imageListCloudTag(sep >= 0 ? lines[i].substring(0, sep) : '')
        var url = (sep >= 0 ? lines[i].substring(sep + 1) : lines[i]).trim()
        if (url && url === usedURL) {
          currentBed = '其他' === label ? 'other' : 'ld246'
          break
        }
      }
    }
    if (!currentBed) {
      if (localURL) {
        currentBed = 'local'
      } else if (lines.length) {
        var firstSep = lines[0].indexOf('|')
        var firstLabel = imageListCloudTag(firstSep >= 0 ? lines[0].substring(0, firstSep) : '')
        currentBed = '其他' === firstLabel ? 'other' : 'ld246'
      } else {
        currentBed = 'local'
      }
    }
    return 'ld246' === currentBed ? 'local' : 'ld246'
  },
  openSwitchDialog: function (oId) {
    var img = null
    for (var i = 0; i < this.images.length; i++) {
      if (this.images[i].oId === oId) {
        img = this.images[i]
        break
      }
    }
    if (!img) {
      return
    }
    this.closeSwitchDialog()
    var hasArticle = !!img.articleId
    var hasOther = this.imageHasOtherBed(img)
    var defaultTarget = this.switchTargetBed(img)
    var html = '<div class="image-list-modal__mask" id="imageListSwitchModal" data-oid="' + imageListEscapeHtml(oId) + '">' +
      '<div class="image-list-modal" role="dialog" aria-modal="true" aria-label="' +
      imageListEscapeHtml(Label.imageListSwitchLabel || '切换图床') + '">' +
      '<div class="image-list-modal__title">' + imageListEscapeHtml(Label.imageListSwitchLabel || '切换图床') + '</div>' +
      '<div class="image-list-modal__row"><div class="image-list-modal__label">' +
      imageListEscapeHtml(Label.imageListSwitchTargetLabel || '目标图床') + '</div>' +
      '<label class="image-list-modal__option"><input type="radio" name="imageListSwitchTarget" value="local"' +
      ('local' === defaultTarget ? ' checked' : '') + '>' +
      imageListEscapeHtml(Label.imageListSwitchLocalLabel || '本地图床') + '</label>' +
      '<label class="image-list-modal__option"><input type="radio" name="imageListSwitchTarget" value="ld246"' +
      ('ld246' === defaultTarget ? ' checked' : '') + '>' +
      imageListEscapeHtml(Label.imageListSwitchCloudLabel || '链滴图床') + '</label>' +
      (hasOther ? '<label class="image-list-modal__option"><input type="radio" name="imageListSwitchTarget" value="other"' +
        ('other' === defaultTarget ? ' checked' : '') + '>' +
        imageListEscapeHtml(Label.imageListSwitchOtherLabel || '其他图床') + '</label>' : '') + '</div>' +
      '<div class="image-list-modal__row"><div class="image-list-modal__label">' +
      imageListEscapeHtml(Label.imageListSwitchScopeLabel || '切换范围') + '</div>' +
      '<label class="image-list-modal__option"><input type="radio" name="imageListSwitchScope" value="single" checked>' +
      imageListEscapeHtml(Label.imageListSwitchCurrentLabel || '当前图片') + '</label>' +
      '<label class="image-list-modal__option' + (hasArticle ? '' : ' image-list-modal__option--disabled') + '">' +
      '<input type="radio" name="imageListSwitchScope" value="article"' + (hasArticle ? '' : ' disabled') + '>' +
      imageListEscapeHtml(Label.imageListSwitchRelatedLabel || '关联文章涉及到的所有图片') + '</label></div>' +
      '<p class="image-list-modal__tip">' +
      imageListEscapeHtml(Label.imageListSwitchTipLabel || '切换会修改文章中的图片链接；缺失的一端会自动上传或下载。') + '</p>' +
      (hasArticle ? '' : '<p class="image-list-modal__tip">' +
        imageListEscapeHtml(Label.imageListSwitchNoArticleLabel || '该图片未关联文章，只能切换当前图片。') + '</p>') +
      '<div class="image-list-modal__actions">' +
      '<button type="button" onclick="admin.imageList.confirmSwitchDialog()">' +
      imageListEscapeHtml(Label.imageListSwitchConfirmLabel || '确定') + '</button>' +
      '<button type="button" onclick="admin.imageList.closeSwitchDialog()">' +
      imageListEscapeHtml(Label.imageListSwitchCancelLabel || '取消') + '</button>' +
      '</div></div></div>'
    $('body').append(html)
    $('#imageListSwitchModal').on('click', function (e) {
      if (e.target === this) {
        admin.imageList.closeSwitchDialog()
      }
    })
  },
  closeSwitchDialog: function () {
    $('#imageListSwitchModal').remove()
  },
  confirmSwitchDialog: function () {
    var modal = $('#imageListSwitchModal')
    if (!modal.length) {
      return
    }
    var oId = String(modal.attr('data-oid') || '')
    var target = modal.find('input[name="imageListSwitchTarget"]:checked').val() || 'local'
    var scopeInput = modal.find('input[name="imageListSwitchScope"]:checked')
    var scope = scopeInput.length && !scopeInput.prop('disabled') ? scopeInput.val() : 'single'
    this.closeSwitchDialog()
    var that = this
    var bedName = 'local' === target ? (Label.imageListSwitchLocalLabel || '本地图床') :
      ('other' === target ? (Label.imageListSwitchOtherLabel || '其他图床') :
        (Label.imageListSwitchCloudLabel || '链滴图床'))
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-list',
      type: 'PUT',
      cache: false,
      data: JSON.stringify({'action': 'switchImages', 'oId': oId, 'target': target, 'scope': scope}),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 !== result.code) {
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg || Label.getFailLabel))
          return
        }
        var msg = '已切换 ' + (result.processed || 0) + ' 张图片到' + bedName
        if (result.failed) {
          msg += '，失败 ' + result.failed + ' 张'
          if (result.errors && result.errors.length) {
            msg += '：' + result.errors[0]
          }
        }
        $('#tipMsg').text(msg)
        that.getImages()
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  switchAll: function (target) {
    var name = 'local' === target ? (Label.imageListSwitchLocalLabel || '本地图床') :
      ('other' === target ? (Label.imageListSwitchOtherLabel || '其他图床') :
        (Label.imageListSwitchCloudLabel || '链滴图床'))
    if (!confirm('确定把所有关联文章的图片切换到' + name + '吗？\n将修改文章中的图片链接，缺失的图片会自动上传或下载，未关联文章的图片不处理。')) {
      return
    }
    var that = this
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-list',
      type: 'PUT',
      cache: false,
      data: JSON.stringify({'action': 'switchAll', 'target': target}),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 !== result.code) {
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg || Label.getFailLabel))
          return
        }
        $('#tipMsg').text(result.msg || Label.imageListTaskStartedLabel || '切换任务已开始')
        if (result.task && result.task.id) {
          that.pendingTaskIds[result.task.id] = true
          that.taskStates[result.task.id] = result.task.status || 'running'
          that.tasks = [result.task].concat(that.tasks || [])
          that.renderTaskStatus()
        }
        that.loadTasks()
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
}

admin.register['image-list'] = {
  'obj': admin.imageList,
  'init': admin.imageList.init,
  'refresh': admin.imageList.getImages,
}
