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
 * Image bed settings for admin (card mode).
 *
 * @author maxf
 */
function imageBedEscapeHtml (str) {
  return String(null == str ? '' : str).
    replace(/&/g, '&amp;').
    replace(/</g, '&lt;').
    replace(/>/g, '&gt;').
    replace(/"/g, '&quot;').
    replace(/'/g, '&#39;')
}

admin.imageBed = {
  data: null,
  /*
   * 初始化
   */
  init: function () {
    try {
      var flash = sessionStorage.getItem('imageBedFlash')
      if (flash) {
        sessionStorage.removeItem('imageBedFlash')
        $('#tipMsg').text(flash)
      }
    } catch (e) {
    }
    this.getSettings()
  },
  /*
   * 获取图床设置与卡片列表
   */
  getSettings: function () {
    var that = this
    $('#imageBedCards').html('<div class="image-bed__loading">' + Label.loadingLabel + '</div>')
    $.ajax({
      url: Label.servePath + '/console/image-bed',
      type: 'GET',
      cache: false,
      success: function (result) {
        if (0 !== result.code) {
          $('#imageBedCards').html('<div class="image-bed__loading">' + imageBedEscapeHtml(result.msg || Label.getFailLabel) + '</div>')
          $('#tipMsg').text(result.msg || Label.getFailLabel)
          return
        }
        that.data = result
        that.render()
      },
      error: function () {
        $('#imageBedCards').html('<div class="image-bed__loading">' + imageBedEscapeHtml(Label.getFailLabel) + '</div>')
      },
    })
  },
  /*
   * 渲染图床卡片：后续新增图床只需后端返回新的 provider 卡片数据
   */
  render: function () {
    var data = this.data
    if (!data || !data.providers) {
      return
    }
    var labels = data.labels || {}
    var html = ''
    for (var i = 0; i < data.providers.length; i++) {
      var p = data.providers[i]
      html += '<div class="image-bed-card' + (p.active ? ' image-bed-card--active' : '') +
        '" data-id="' + imageBedEscapeHtml(p.id) + '">'
      html += '<div class="image-bed-card__head">'
      html += '<span class="image-bed-card__name">' + imageBedEscapeHtml(p.name) + '</span>'
      if (p.active) {
        html += '<span class="image-bed-card__badge">' + imageBedEscapeHtml(labels.current) + '</span>'
      }
      html += '</div>'
      html += '<div class="image-bed-card__desc">' + imageBedEscapeHtml(p.description) + '</div>'

      if (p.linkUrl) {
        html += '<div class="image-bed-card__link-row"><a class="image-bed-card__link" href="' +
          imageBedEscapeHtml(p.linkUrl) + '" target="_blank" rel="noopener noreferrer">' +
          imageBedEscapeHtml(p.linkLabel || p.linkUrl) + '</a></div>'
      }

      if (p.fields && p.fields.length > 0) {
        html += '<div class="image-bed-card__fields">'
        for (var j = 0; j < p.fields.length; j++) {
          var f = p.fields[j]
          var type = f.type === 'number' ? 'number' : 'text'
          html += '<label class="image-bed-field">'
          html += '<span class="image-bed-field__label">' + imageBedEscapeHtml(f.label) + '</span>'
          html += '<input class="image-bed-field__input" type="' + type + '" name="' +
            imageBedEscapeHtml(f.name) + '" value="' + imageBedEscapeHtml(f.value) + '"'
          if (type === 'number') {
            html += ' min="1" max="500" step="1"'
          }
          html += '/>'
          if (f.hint) {
            html += '<span class="image-bed-field__hint">' + imageBedEscapeHtml(f.hint) + '</span>'
          }
          html += '</label>'
        }
        html += '</div>'
      }

      html += '<div class="image-bed-card__foot">'
      if (p.fields && p.fields.length > 0) {
        html += '<button class="btn" onclick="admin.imageBed.save(\'' + imageBedEscapeHtml(p.id) + '\')">' +
          imageBedEscapeHtml(labels.saveButton) + '</button>'
      }
      if (!p.active) {
        html += '<button class="btn btn--primary" onclick="admin.imageBed.switchTo(\'' + imageBedEscapeHtml(p.id) + '\')">' +
          imageBedEscapeHtml(labels.switchButton) + '</button>'
      }
      html += '</div>'

      html += '</div>'
    }
    $('#imageBedCards').html(html)
  },
  /*
   * 保存当前图床的配置项
   */
  save: function (id) {
    var provider = null
    var providers = (this.data && this.data.providers) || []
    for (var i = 0; i < providers.length; i++) {
      if (providers[i].id === id) {
        provider = providers[i]
        break
      }
    }
    var action = (provider && provider.saveAction) || 'save'
    var requestJSONObject = {
      'action': action,
    }
    $('.image-bed-card[data-id="' + id + '"] .image-bed-field__input').each(function () {
      requestJSONObject[$(this).attr('name')] = $(this).val()
    })

    var that = this
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-bed',
      type: 'PUT',
      cache: false,
      data: JSON.stringify(requestJSONObject),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 !== result.code) {
          // 校验失败（例如 B3 Key 与链滴不一致）时用红字显示链滴返回的真实原因
          $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg || Label.getFailLabel))
          return
        }
        $('#tipMsg').text(result.msg)
        if ('saveB3Key' === action) {
          // B3 Key 变化后页面注入的上传令牌已失效，刷新页面让新令牌生效
          try {
            sessionStorage.setItem('imageBedFlash', result.msg)
          } catch (e) {
          }
          setTimeout(function () {
            window.location.reload()
          }, 500)
          return
        }
        that.getSettings()
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  /*
   * 切换当前使用的图床
   */
  switchTo: function (id) {
    var labels = (this.data && this.data.labels) || {}
    if (!confirm(labels.switchConfirm || Label.getFailLabel)) {
      return
    }

    var that = this
    $('#loadMsg').text(Label.loadingLabel)
    $.ajax({
      url: Label.servePath + '/console/image-bed',
      type: 'PUT',
      cache: false,
      data: JSON.stringify({
        'action': 'switch',
        'imageBed': id,
      }),
      success: function (result) {
        $('#loadMsg').text('')
        if (0 === result.code) {
          $('#tipMsg').text(result.msg)
          that.getSettings()
          // 上传地址和令牌由服务端随管理页面注入，切换后必须刷新页面才能生效
          setTimeout(function () {
            window.location.reload()
          }, 500)
        } else {
          $('#tipMsg').text(result.msg || Label.getFailLabel)
        }
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
}

/*
 * 注册到 admin 进行管理
 */
admin.register['image-bed'] = {
  'obj': admin.imageBed,
  'init': admin.imageBed.init,
  'refresh': admin.imageBed.getSettings,
}
