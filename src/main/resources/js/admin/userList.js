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
import { TablePaginate } from './tablePaginate'
/**
 * user list for admin
 *
 * @author <a href="http://vanessa.b3log.org">Liyuan Li</a>
 * @author <a href="http://88250.b3log.org">Liang Ding</a>
 * @version 1.2.0.1, Apr 6, 2020
 */

/* user-list 相关操作 */
admin.userList = {
  tablePagination: new TablePaginate('user'),
  pageInfo: {
    currentCount: 1,
    pageCount: 1,
    currentPage: 1,
  },
  userInfo: {
    'oId': '',
    'userRole': '',
  },
  /*
   * 初始化 table, pagination
   */
  init: function (page) {
    this.tablePagination.buildTable([
      {
        style: 'padding-left: 12px;',
        text: Label.userNameLabel,
        index: 'userName',
        width: 230,
      }, {
        style: 'padding-left: 12px;',
        text: Label.roleLabel,
        index: 'isAdmin',
        width: 120,
      }])

    this.tablePagination.initPagination()
    this.getList(page)

    $('#userUpdate').dialog({
      width: 700,
      height: Math.min(850, Math.max(360, $(window).height() - 130)),
      'modal': true,
      'hideFooter': true,
    })
  },
  /*
   * 根据当前页码获取列表
   * @pagNum 当前页码
   */
  getList: function (pageNum) {
    $('#loadMsg').text(Label.loadingLabel)
    $('#tipMsg').text('')
    this.pageInfo.currentPage = pageNum
    var that = this

    $.ajax({
      url: Label.servePath + '/console/users/' + pageNum + '/' +
        Label.PAGE_SIZE + '/' + Label.WINDOW_SIZE,
      type: 'GET',
      cache: false,
      success: function (result, textStatus) {
        $('#tipMsg').text(result.msg)
        if (0 !== result.code) {
          $('#loadMsg').text('')
          return
        }

        var users = result.users
        var userData = []
        admin.userList.pageInfo.currentCount = users.length
        admin.userList.pageInfo.pageCount = result.pagination.paginationPageCount
        if (users.length < 1) {
          $('#tipMsg').text('No user  ' + Label.reportIssueLabel)
          $('#loadMsg').text('')
          return
        }
        admin.showUploadTip()

        for (var i = 0; i < users.length; i++) {
          userData[i] = {}
          userData[i].userName = `${users[i].userName} 
&nbsp; <a target="_blank" href="https://ld246.com/member/${users[i].userName}" title="社区个人主页"><span class="icon-hacpai"></span></a>`

          if ('adminRole' === users[i].userRole) {
            userData[i].isAdmin = '&nbsp;' + Label.administratorLabel
            userData[i].expendRow = '<a href=\'javascript:void(0)\' onclick="admin.userList.get(\'' +
              users[i].oId + '\', \'' + users[i].userRole + '\')">' +
              Label.updateLabel + '</a>'
          } else {
            userData[i].expendRow = '<a href=\'javascript:void(0)\' onclick="admin.userList.get(\'' +
              users[i].oId + '\', \'' + users[i].userRole + '\')">' +
              Label.updateLabel + '</a>\
                                <a href=\'javascript:void(0)\' onclick="admin.userList.del(\'' +
              users[i].oId + '\', \'' + encodeURIComponent(users[i].userName) +
              '\')">' + Label.removeLabel + '</a> ' +
              '<a href=\'javascript:void(0)\' onclick="admin.userList.changeRole(\'' +
              users[i].oId + '\')">' + Label.changeRoleLabel + '</a>'
            if ('defaultRole' === users[i].userRole) {
              userData[i].isAdmin = Label.commonUserLabel
            } else {
              userData[i].isAdmin = Label.visitorUserLabel
            }
          }

          that.tablePagination.updateTablePagination(userData, pageNum,
            result.pagination)

        }
        $('#loadMsg').text('')
      },
    })
  },
  /*
   * 获取用户
   * @id 用户 id
   */
  get: function (id, userRole) {
    $('#loadMsg').text(Label.loadingLabel)
    $('#tipMsg').text('')
    $('#userUpdate').dialog('open')

    $.ajax({
      url: Label.servePath + '/console/user/' + id,
      type: 'GET',
      cache: false,
      success: function (result, textStatus) {
        $('#tipMsg').text(result.msg)
        if (0 !== result.code) {
          $('#loadMsg').text('')
          return
        }

        var user = result.user
        var ld246Id = user.userGitHubId || ''
        var bound = ld246Id !== ''

        $('#userURLUpdate').val(user.userURL)
        $('#userAvatarUpdate').val(user.userAvatar)
        $('#userNameUpdate').val(user.userName).data('userInfo', {
          'oId': id,
          'userRole': userRole,
        })

        var $status = $('#ld246BindStatus')
        if (bound) {
          $status.text(Label.ld246BoundLabel).
            removeClass('user-admin__badge--off').
            addClass('user-admin__badge--on')
          $('#ld246BoundInfo').text((user.userName || '') + ' / ' + ld246Id)
          $('#ld246UnbindButton').prop('disabled', false)
        } else {
          $status.text(Label.ld246UnboundLabel).
            removeClass('user-admin__badge--on').
            addClass('user-admin__badge--off')
          $('#ld246BoundInfo').text('')
          $('#ld246UnbindButton').prop('disabled', true)
        }
        $('#userResetNewPassword').val('')
        $('#userResetNewPasswordConfirm').val('')

        $('#loadMsg').text('')
      },
    })
  },
  /*
   * 通过链滴 OAuth 授权绑定链滴账号（授权成功后自动写入链滴用户 ID 并同步头像）
   */
  authBindLD246: function () {
    var referer = Label.servePath + '/admin-index.do#tools/user-list'
    window.location.href = Label.servePath + '/login/redirect?bind=1&referer=' + encodeURIComponent(referer)
  },
  /*
   * 解除链滴账号绑定
   */
  unbindLD246: function () {
    if (!confirm(Label.unbindLD246ConfirmLabel)) {
      return
    }
    var userInfo = $('#userNameUpdate').data('userInfo')
    $('#loadMsg').text(Label.loadingLabel)
    $('#tipMsg').text('')
    $.ajax({
      url: Label.servePath + '/console/user/' + userInfo.oId + '/ld246',
      type: 'DELETE',
      cache: false,
      success: function (result) {
        $('#loadMsg').text('')
        $('#tipMsg').text(result.msg)
        if (0 !== result.code) {
          return
        }
        admin.userList.get(userInfo.oId, userInfo.userRole)
        admin.userList.getList(admin.userList.pageInfo.currentPage)
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  /*
   * 重置用户密码（管理员操作）
   */
  resetPassword: function () {
    var userInfo = $('#userNameUpdate').data('userInfo')
    var newPassword = $('#userResetNewPassword').val()
    var confirmPassword = $('#userResetNewPasswordConfirm').val()
    if (newPassword.length < 6 || newPassword.length > 128) {
      $('#tipMsg').text(Label.userPasswordInvalidLabel)
      $('#userResetNewPassword').focus()
      return
    }
    if (newPassword !== confirmPassword) {
      $('#tipMsg').text(Label.userPasswordMismatchLabel)
      $('#userResetNewPasswordConfirm').focus()
      return
    }

    $('#loadMsg').text(Label.loadingLabel)
    $('#tipMsg').text('')
    $.ajax({
      url: Label.servePath + '/console/user/password/' + userInfo.oId,
      type: 'PUT',
      cache: false,
      data: JSON.stringify({
        'newPassword': newPassword,
      }),
      success: function (result) {
        $('#loadMsg').text('')
        $('#tipMsg').text(result.msg)
        if (0 !== result.code) {
          return
        }
        $('#userResetNewPassword').val('')
        $('#userResetNewPasswordConfirm').val('')
      },
      error: function () {
        $('#loadMsg').text('')
        $('#tipMsg').text(Label.getFailLabel)
      },
    })
  },
  /*
   * 更新用户
   */
  update: function () {
    if (this.validate('Update')) {
      $('#loadMsg').text(Label.loadingLabel)
      $('#tipMsg').text('')

      var userInfo = $('#userNameUpdate').data('userInfo')
      var requestJSONObject = {
        'userName': $('#userNameUpdate').val(),
        'oId': userInfo.oId,
        'userURL': $('#userURLUpdate').val(),
        'userRole': userInfo.userRole,
        'userAvatar': $('#userAvatarUpdate').val(),
      }

      $.ajax({
        url: Label.servePath + '/console/user/',
        type: 'PUT',
        cache: false,
        data: JSON.stringify(requestJSONObject),
        success: function (result, textStatus) {
          $('#loadMsg').text('')
          if (0 !== result.code) {
            // 校验失败（例如 B3 Key 与链滴不一致）时保留弹窗，用红字显示真实原因
            $('#tipMsg').empty().append($('<span class="upload-tip-error"></span>').text(result.msg))
            return
          }
          $('#userUpdate').dialog('close')
          $('#tipMsg').text(result.msg)
          admin.userList.getList(admin.userList.pageInfo.currentPage)
        },
      })
    }
  },
  /*
   * 删除用户
   * @id 用户 id
   * @userName 用户名称
   */
  del: function (id, userName) {
    var isDelete = confirm(Label.confirmRemoveLabel + Label.userLabel + '"' +
      htmlDecode(userName) + '"?')
    if (isDelete) {
      $('#loadMsg').text(Label.loadingLabel)
      $('#tipMsg').text('')

      $.ajax({
        url: Label.servePath + '/console/user/' + id,
        type: 'DELETE',
        cache: false,
        success: function (result, textStatus) {
          $('#tipMsg').text(result.msg)
          if (0 !== result.code) {
            $('#loadMsg').text('')
            return
          }

          var pageNum = admin.userList.pageInfo.currentPage
          if (admin.userList.pageInfo.currentCount === 1 &&
            admin.userList.pageInfo.pageCount !== 1 &&
            admin.userList.pageInfo.currentPage ===
            admin.userList.pageInfo.pageCount) {
            admin.userList.pageInfo.pageCount--
            pageNum = admin.userList.pageInfo.pageCount
          }
          var hashList = window.location.hash.split('/')
          if (pageNum !== parseInt(hashList[hashList.length - 1])) {
            admin.setHashByPage(pageNum)
          }
          admin.userList.getList(pageNum)

          $('#loadMsg').text('')
        },
      })
    }
  },
  /**
   * 修改角色
   * @param id
   */
  changeRole: function (id) {
    $('#tipMsg').text('')
    $.ajax({
      url: Label.servePath + '/console/changeRole/' + id,
      type: 'GET',
      cache: false,
      success: function (result, textStatus) {
        $('#tipMsg').text(result.msg)
        if (0 !== result.code) {
          $('#loadMsg').text('')
          return
        }

        var pageNum = admin.userList.pageInfo.currentPage
        if (admin.userList.pageInfo.currentCount === 1 &&
          admin.userList.pageInfo.pageCount !== 1 &&
          admin.userList.pageInfo.currentPage ===
          admin.userList.pageInfo.pageCount) {
          admin.userList.pageInfo.pageCount--
          pageNum = admin.userList.pageInfo.pageCount
        }
        var hashList = window.location.hash.split('/')
        if (pageNum !== parseInt(hashList[hashList.length - 1])) {
          admin.setHashByPage(pageNum)
        }
        admin.userList.getList(pageNum)

        $('#loadMsg').text('')
      },
    })
  },
  /*
   * 验证字段
   * @status 更新或者添加时进行验证
   */
  validate: function (status) {
    if (!status) {
      status = ''
    }
    var userName = $('#userName' + status).val().replace(/(^\s*)|(\s*$)/g, '')
    if (2 > userName.length || userName.length > 20) {
      $('#tipMsg').text(Label.nameTooLongLabel)
      $('#userName' + status).focus()
    } else {
      return true
    }

    return false
  },
}

/*
 * 注册到 admin 进行管理
 */
admin.register['user-list'] = {
  'obj': admin.userList,
  'init': admin.userList.init,
  'refresh': admin.userList.getList,
}
