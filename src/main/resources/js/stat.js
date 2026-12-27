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
import $ from 'jquery'

/**
 * Local article statistics client.
 * <p>
 * Replaces the third-party uvstat client: view counts and comment counts are served by this Solo instance
 * (/article/stats, /article/view/inc, /article/comment/inc, /article/comment/dec) and merged with historical
 * ld246 counts on the server side. The public methods keep the uvstat interface so that existing skins and
 * admin pages keep working.
 * </p>
 */

const parseCount = (text) => parseInt(String(text === null || text === undefined ? '' : text).
  trim().
  replace(/,/g, '').
  replace(/ /g, ''), 10) || 0

export default class LocalStat {
  constructor (options) {
    const defaultLocation = {hash: false, pathname: true, search: false}
    this.options = Object.assign({
      cache: false,
      cacheId: 'uvstat',
      renderName: 'uvstaturl',
      renderCmtName: 'uvstatcmt',
      location: defaultLocation,
      timeout: 5000,
    }, options || {})
    if (options && options.location) {
      this.options.location = Object.assign({}, defaultLocation, options.location)
    }
    this._addPromise = Promise.resolve()
  }

  servePath () {
    return (window.Label && Label.servePath) ? Label.servePath : ''
  }

  url (path) {
    return this.servePath() + path
  }

  postJSON (path, data) {
    return new Promise((resolve) => {
      $.ajax({
        url: this.url(path),
        type: 'POST',
        contentType: 'application/json; charset=UTF-8',
        dataType: 'json',
        data: JSON.stringify(data || {}),
        cache: false,
        timeout: this.options.timeout,
        success: (res) => resolve(res || null),
        error: () => resolve(null),
      })
    })
  }

  getStats (urls, ids) {
    return this.postJSON('/article/stats', {urls: urls || [], ids: ids || []}).then((res) => {
      if (res && 0 === res.code && res.data) {
        return {views: res.data.views || {}, comments: res.data.comments || {}}
      }
      return {views: {}, comments: {}}
    })
  }

  /**
   * Gets view counts for the specified items, each item is {url: '...'}.
   * Kept for uvstat API compatibility.
   */
  getStat (items) {
    const urls = (items || []).map((item) => String(item && item.url || '').toLowerCase()).
      filter((url) => !!url)
    return this.getStats(urls, []).then((data) => data.views)
  }

  /**
   * Gets comment counts for the specified items, each item is {id: '...'}.
   * Kept for uvstat API compatibility.
   */
  getCmtStat (items) {
    const ids = (items || []).map((item) => String(item && item.id || '')).
      filter((id) => !!id)
    return this.getStats([], ids).then((data) => data.comments)
  }

  /**
   * Counts one view for the current page.
   */
  addStat () {
    let url = location.origin
    if (this.options.location.pathname) {
      url += location.pathname
    }
    if (this.options.location.search) {
      url += location.search
    }
    if (this.options.location.hash) {
      url += location.hash
    }
    url = url.toLowerCase()
    if (this.options.cache) {
      try {
        const cached = JSON.parse(localStorage.getItem(this.options.cacheId) || '[]')
        if (cached.includes(url)) {
          return Promise.resolve(null)
        }
        cached.push(url)
        localStorage.setItem(this.options.cacheId, JSON.stringify(cached))
      } catch (e) {
        // ignore storage errors
      }
    }
    this._addPromise = this.postJSON('/article/view/inc', {url: url})
    return this._addPromise
  }

  /**
   * Renders view counts for all [data-uvstaturl] elements.
   * Waits for the view increment of the current page so that the site total includes it.
   */
  renderStat () {
    const attr = 'data-' + this.options.renderName
    const elements = Array.from(document.querySelectorAll('[' + attr + ']'))
    if (0 === elements.length) {
      return Promise.resolve()
    }
    const urlSet = {}
    elements.forEach((el) => {
      const url = (el.getAttribute(attr) || '').trim().toLowerCase()
      if (url) {
        urlSet[url] = true
      }
      el.setAttribute('data-ocount', String(parseCount(el.textContent)))
    })
    const urls = Object.keys(urlSet)
    return Promise.resolve(this._addPromise).then(() => this.getStats(urls, [])).then((data) => {
      elements.forEach((el) => {
        const url = (el.getAttribute(attr) || '').trim().toLowerCase()
        if (!url) {
          return
        }
        const count = data.views[url]
        if (typeof count === 'number' && count >= 0) {
          el.textContent = String(count)
        }
      })
    })
  }

  /**
   * Renders comment counts for all [data-uvstatcmt] elements.
   * @param after optional callback (element, count) invoked for every element
   */
  renderCmtStat (after) {
    const attr = 'data-' + this.options.renderCmtName
    const elements = Array.from(document.querySelectorAll('[' + attr + ']'))
    if (0 === elements.length) {
      return Promise.resolve()
    }
    const callback = after || (window.utilOptions && window.utilOptions.cmtCountCB)
    const idSet = {}
    elements.forEach((el) => {
      const id = (el.getAttribute(attr) || '').trim()
      if (id) {
        idSet[id] = true
      }
      el.setAttribute('data-ocount', String(parseCount(el.textContent)))
    })
    const ids = Object.keys(idSet)
    return this.getStats([], ids).then((data) => {
      elements.forEach((el) => {
        const id = (el.getAttribute(attr) || '').trim()
        if (!id) {
          return
        }
        const count = data.comments[id]
        const val = (typeof count === 'number' && count >= 0) ?
          count : parseCount(el.getAttribute('data-ocount'))
        el.textContent = String(val)
        if (callback) {
          callback(el, val)
        }
      })
    })
  }

  /**
   * Changes the local comment count after a comment is posted (+1) or removed (-1) through vcomment.
   * @param articleId article id
   * @param delta 1 or -1
   */
  changeComment (articleId, delta) {
    if (!articleId) {
      return Promise.resolve(null)
    }
    const path = delta < 0 ? '/article/comment/dec' : '/article/comment/inc'
    return this.postJSON(path, {id: String(articleId)}).then((res) => {
      if (res && 0 === res.code && res.data && typeof res.data.count === 'number') {
        const count = res.data.count
        const attr = 'data-' + this.options.renderCmtName
        document.querySelectorAll('[' + attr + ']').forEach((el) => {
          const id = (el.getAttribute(attr) || '').trim()
          if (id === String(articleId)) {
            el.textContent = String(count)
            el.setAttribute('data-ocount', String(count))
            if (window.utilOptions && window.utilOptions.cmtCountCB) {
              window.utilOptions.cmtCountCB(el, count)
            }
          }
        })
      }
      return res
    })
  }
}
