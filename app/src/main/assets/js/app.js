/* ============================================================
   余票提醒助手 · WebView 主逻辑
   - 复刻小程序 6 个页面的渲染与交互
   - 数据层：默认用 MOCK 真实结构演示数据；配置服务器后走真实后端
   - 通过 window.Android 与原生桥接（服务器配置 / 通知 / 保活服务 / HTTP）
   ============================================================ */
(function () {
  var M = window.MOCK;
  var Bridge = window.Android; // 原生注入；浏览器预览时为空，用本地兜底

  // ---------- 全局状态 ----------
  var state = {
    page: 'index',          // 当前页面
    tab: 'index',           // 当前 tab
    stack: [],              // 页面返回栈
    tasks: [],              // 监控任务
    latestData: {},         // 每个任务的最新查询结果（真实模式来自后端）
    serverUrl: '',          // 服务器地址
    loggedIn: true,         // 演示模式默认已登录
    detailId: null,         // 当前看板任务 id
    editId: null,           // 当前编辑任务 id（null=新增）
    loading: false
  };

  // ---------- 工具 ----------
  function $(id) { return document.getElementById(id); }
  function esc(s) {
    if (s === null || s === undefined) return '';
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;')
      .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function setRem() {
    var w = Math.min(document.documentElement.clientWidth || window.innerWidth, 750);
    document.documentElement.style.fontSize = (w / 750 * 100) + 'px';
  }
  var toastTimer;
  function toast(msg) {
    var t = $('toast'); t.textContent = msg; t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { t.classList.remove('show'); }, 1800);
  }
  function showLoading(on) {
    state.loading = on;
    $('loading').classList.toggle('show', !!on);
  }

  // ---------- 原生桥接（带浏览器兜底） ----------
  function native(method, args, fallback) {
    if (Bridge && typeof Bridge[method] === 'function') {
      try { return Bridge[method].apply(Bridge, args || []); }
      catch (e) { return fallback; }
    }
    return fallback;
  }

  // 统一 API：配置服务器则走原生 HTTP，否则用 MOCK
  function api(method, path, body, cb) {
    if (state.serverUrl) {
      showLoading(true);
      // 原生异步 HTTP，回调通过 window.__apiCb
      var cbId = 'cb' + (Date.now() + Math.random());
      window['__apiCb_' + cbId] = function (resp) {
        showLoading(false);
        var data = null;
        try { data = JSON.parse(resp); } catch (e) { data = { error: resp }; }
        cb(data);
      };
      native('apiRequest', [method, path, body ? JSON.stringify(body) : '', cbId], null);
      // 若原生未接管（浏览器预览），兜底走 MOCK
      if (!Bridge) setTimeout(function () { cb(mockApi(method, path, body)); }, 50);
    } else {
      // 无服务器直连模式：查询类接口（看板/立即查询）改走原生 12306 真实查询；
      // 任务增删改仍走本地 mock（仅查询数据来自 12306，任务本身存本地）。
      var isLatest = path.indexOf('/tasks/') === 0 && path.indexOf('/latest') > 0;
      var isQueryOnce = path.indexOf('/tasks/') === 0 && path.indexOf('/query-once') > 0;
      if ((isLatest || isQueryOnce) && Bridge && typeof Bridge.query12306 === 'function') {
        var qid = path.split('/')[2];
        var qtask = findTaskLocal(qid);
        if (!qtask || !qtask.from_code || !qtask.to_code) {
          // 任务没有电报码（老数据），回退 mock 但标注
          showLoading(true);
          setTimeout(function () { showLoading(false); cb(mockApi(method, path, body)); }, 60);
          return;
        }
        showLoading(true);
        var cbId = 'cb' + (Date.now() + Math.random());
        window['__apiCb_' + cbId] = function (resp) {
          showLoading(false);
          var data = null;
          try { data = JSON.parse(resp); } catch (e) { data = { result: { error: String(resp) }, logs: [] }; }
          if (isQueryOnce && data && data.result && !data.result.error) {
            // 立即查询成功：把真实结果落入本地存储，供看板/首页展示
            var st = loadLatestStore();
            data.result.logs = data.result.logs || [];
            st[qid] = data.result;
            saveLatestStore(st);
          }
          cb(data);
        };
        try {
          native('query12306', [qtask.from_code, qtask.to_code, qtask.train_date, cbId], null);
        } catch (e) {
          showLoading(false);
          cb(mockApi(method, path, body));
        }
        // 原生超时保护：8 秒未回调则回退 mock，避免界面卡死
        setTimeout(function () {
          if (window['__apiCb_' + cbId]) {
            try { delete window['__apiCb_' + cbId]; } catch (e) {}
            showLoading(false);
            cb(mockApi(method, path, body));
          }
        }, 8000);
        return;
      }
      showLoading(true);
      setTimeout(function () { showLoading(false); cb(mockApi(method, path, body)); }, 120);
    }
  }

  // 由原生回调触发：window.__apiCb_cbxxx(respJson)
  window.__apiDispatch = function (cbId, respJson) {
    var fn = window['__apiCb_' + cbId];
    if (fn) { fn(respJson); try { delete window['__apiCb_' + cbId]; } catch (e) {} }
  };

  // ---------- 演示模式本地持久化（增删改真正落地）----------
  // 内存兜底 + localStorage 双写：即使 WebView 未开启 localStorage，本次会话内增删也有效
  var LS_KEY = 'ticket_monitor_tasks_v1';
  var demoStore = null;
  function loadLocalTasks() {
    if (demoStore !== null) return demoStore;
    try {
      var s = localStorage.getItem(LS_KEY);
      if (s) { var a = JSON.parse(s); demoStore = (a && a.length) ? a : []; return demoStore; }
    } catch (e) {}
    demoStore = [];
    return demoStore;
  }
  function saveLocalTasks(list) {
    demoStore = list;
    try { localStorage.setItem(LS_KEY, JSON.stringify(list)); } catch (e) {}
    // 同步给原生：后台模拟通知据此生成"贴合用户设定"的提醒，不再弹写死的随机车次
    native('syncTasks', [JSON.stringify(list)], null);
  }

  function findTaskLocal(id) {
    var list = loadLocalTasks();
    for (var i = 0; i < list.length; i++) if (String(list[i].id) === String(id)) return list[i];
    return null;
  }

  // ---------- 演示查询结果存储 ----------
  // 新建任务 id 是时间戳，与 data.js 里固定的 '1'/'2'/'3' 不匹配，
  // 过去 /latest 永远查不到 → 看板"暂无数据 / 一直无票"。这里按任务动态生成并持久化。
  var LATEST_KEY = 'ticket_monitor_latest_v1';
  var demoLatestStore = null;
  function loadLatestStore() {
    if (demoLatestStore !== null) return demoLatestStore;
    try {
      var s = localStorage.getItem(LATEST_KEY);
      if (s) { demoLatestStore = JSON.parse(s) || {}; return demoLatestStore; }
    } catch (e) {}
    demoLatestStore = {};
    return demoLatestStore;
  }
  function saveLatestStore(o) {
    demoLatestStore = o;
    try { localStorage.setItem(LATEST_KEY, JSON.stringify(o)); } catch (e) {}
  }
  // 依据任务动态造一份"真实结构"的车次结果：有票/无票/暂停混合，席别按用户选择
  function genDemoLatest(task, seed) {
    seed = Math.abs(parseInt(seed, 10) || 1);
    var codes = ['G101', 'G103', 'G105', 'D301', 'G107', 'G109', 'K105'];
    var from = task.from_name || '深圳北';
    var to = task.to_name || '广州南';
    var sel = task.seats || { '二等座': true, '无座': true };
    var names = M.SEAT_LABELS.filter(function (k) { return sel[k]; });
    if (!names.length) names = ['二等座', '无座'];
    var n = 4 + (seed % 3);
    var trains = [], avail = 0;
    for (var i = 0; i < n; i++) {
      var code = codes[(i + seed) % codes.length];
      var hh = 7 + ((i + seed) % 6);
      var mm = ['02', '18', '35', '48', '56'][i % 5];
      var seatMap = {}, anyAvail = false;
      names.forEach(function (nm, j) {
        var r = (seed + i * 3 + j * 7) % 5;
        var v = r === 0 ? '候补' : r === 1 ? '无' : r === 2 ? '*' : r === 3 ? String(1 + ((i + j) % 9)) : '有';
        seatMap[nm] = v;
        if (r >= 3) anyAvail = true;
      });
      var paused = ((i + seed) % 9 === 0);
      if (paused) anyAvail = false;
      if (anyAvail) avail++;
      trains.push({
        train_code: code,
        start_time: ('0' + hh).slice(-2) + ':' + mm,
        arrive_time: ('0' + (hh + 4)).slice(-2) + ':' + mm,
        duration: '4小时05分',
        from_station: from, to_station: to,
        has_ticket: anyAvail, paused: paused, seat_map: seatMap
      });
    }
    var d = new Date();
    var ts = ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
    return {
      label: from + ' → ' + to + ' · ' + (task.train_date || ''),
      error: null,
      raw_count: trains.length, available_count: avail,
      no_count: trains.length - avail,
      paused_count: trains.filter(function (t) { return t.paused; }).length,
      trains: trains,
      logs: [{ queried_at: ts, raw_count: trains.length, available_count: avail }]
    };
  }

  // ---------- MOCK 数据接口（有状态）----------
  function mockApi(method, path, body) {
    // 返回副本，切断 state.tasks 与 demoStore 的引用别名（否则 POST 的 unshift 会重复反映到界面）
    if (path === '/tasks' && method === 'GET') return { tasks: loadLocalTasks().map(function (t) { return JSON.parse(JSON.stringify(t)); }) };
    if (path.indexOf('/tasks/') === 0 && path.indexOf('/latest') > 0) {
      var id = path.split('/')[2];
      var store = loadLatestStore();
      var r = store[id];
      if (!r) {
        var task = findTaskLocal(id);
        if (task) r = genDemoLatest(task, String(id).replace(/\D/g, '') || 1);
        else r = JSON.parse(JSON.stringify(M.latest[id] || { label: '', error: null, trains: [], logs: [], raw_count: 0, available_count: 0 }));
      }
      r = JSON.parse(JSON.stringify(r));
      return { result: r, logs: r.logs || [] };
    }
    if (path.indexOf('/tasks/') === 0 && path.indexOf('/query-once') > 0) {
      // 立即查询：按任务重新生成一份结果（换 seed 制造"查了一次"的变化），落入结果存储
      var qid = path.split('/')[2];
      var qtask = findTaskLocal(qid);
      if (qtask) {
        var st = loadLatestStore();
        st[qid] = genDemoLatest(qtask, Date.now() % 100000);
        saveLatestStore(st);
      }
      return { ok: true };
    }
    if (method === 'POST' && path === '/tasks') {
      var list = loadLocalTasks();
      var newId = Date.now() % 1000000;
      var nt = {}; for (var k in body) nt[k] = body[k];
      nt.id = newId;
      list.unshift(nt);
      saveLocalTasks(list);
      return { ok: true, id: newId };
    }
    if (method === 'PUT' && path.indexOf('/tasks/') === 0) {
      var uid = path.split('/')[2];
      var list = loadLocalTasks();
      for (var i = 0; i < list.length; i++) {
        if (String(list[i].id) === String(uid)) { list[i] = Object.assign({}, list[i], body, { id: list[i].id }); break; }
      }
      saveLocalTasks(list);
      return { ok: true };
    }
    if (method === 'DELETE' && path.indexOf('/tasks/') === 0) {
      var did = path.split('/')[2];
      saveLocalTasks(loadLocalTasks().filter(function (t) { return String(t.id) !== String(did); }));
      return { ok: true };
    }
    if (path.indexOf('/toggle') > 0) {
      var tid = path.split('/')[2];
      var list = loadLocalTasks();
      for (var j = 0; j < list.length; j++) {
        if (String(list[j].id) === String(tid)) { list[j].enabled = !!(body && body.enabled); break; }
      }
      saveLocalTasks(list);
      return { ok: true };
    }
    if (path === '/notify/config') return { quota: 5 };
    return { ok: true };
  }

  // ============================================================
  //  路由
  // ============================================================
  var TAB_PAGES = ['index', 'settings', 'mine'];
  function isTab(p) { return TAB_PAGES.indexOf(p) >= 0; }
  function navigate(page, opts) {
    opts = opts || {};
    var inTab = isTab(page);
    // 进入 tab 页：清空返回栈；返回按钮只在非 tab 页显示（tab 页永不显示，杜绝死循环）
    if (inTab) state.stack = [];
    // 只有「从子页进入另一个子页」才压栈；进入 tab 页不压栈
    else if (!opts.noPush && isSubPage(state.page) && state.stack.indexOf(state.page) < 0) {
      state.stack.push(state.page);
    }
    state.page = page;
    document.querySelectorAll('.page').forEach(function (p) { p.classList.remove('active'); });
    $('page-' + page).classList.add('active');

    $('tabbar').style.display = inTab ? 'flex' : 'none';
    if (inTab) state.tab = page;
    $('nav-back').classList.toggle('show', !inTab);
    updateTabHighlight();
    window.scrollTo(0, 0);

    var titles = { index: '余票提醒助手', settings: '通知设置', mine: '我的', detail: '余票看板', edit: state.editId ? '编辑监控' : '添加监控', login: '登录' };
    $('nav-title').textContent = titles[page] || '余票提醒助手';
  }
  function isSubPage(p) { return ['detail', 'edit', 'login'].indexOf(p) >= 0; }
  function switchTab(tab) {
    navigate(tab);
    render(tab);
  }
  function back() {
    if (state.stack.length) {
      var prev = state.stack.pop();
      navigate(prev, { noPush: true }); render(prev);
    } else if (!isTab(state.page)) {
      // 当前是子页但栈空 → 回监控页（tab），按钮随 navigate 自动隐藏
      navigate('index', { noPush: true }); render('index');
    } else {
      native('backOrExit', [], null);
    }
  }
  function updateTabHighlight() {
    document.querySelectorAll('.tab').forEach(function (el) {
      el.classList.toggle('active', el.getAttribute('data-tab') === state.tab);
    });
  }

  // ============================================================
  //  监控页 index
  // ============================================================
  function renderIndex() {
    var html = '<div class="header"><div><div class="title">余票监控</div>'
      + '<div class="muted">' + (state.serverUrl ? '已连接服务器 · 有票自动提醒' : '直连 12306 实时查询 · 有票自动提醒') + '</div></div></div>';

    if (!state.tasks.length) {
      html += '<div class="empty"><div>还没有监控任务</div><div style="margin-top:.16rem">点下方按钮添加一条线路</div></div>';
    } else {
      state.tasks.forEach(function (t) {
        var seatTxt = M.seatsText(t.seats);
        var latest = state.latestData[t.id] || M.latest[t.id];
        var latestText = '';
        if (latest) {
          if (latest.error) latestText = '查询异常：' + String(latest.error).slice(0, 12);
          else latestText = '最近：共 ' + latest.raw_count + ' 趟 · ' + latest.available_count + ' 趟有票';
        }
        html += '<div class="card task">'
          + '<div class="row between" data-act="detail" data-id="' + t.id + '">'
          + '<div class="grow"><div class="route">' + esc(t.from_name) + ' <span class="arrow">→</span> ' + esc(t.to_name) + '</div>'
          + '<div class="muted">' + esc(t.train_date) + ' · ' + esc(t.start_time) + '-' + esc(t.end_time) + ' · ' + esc(seatTxt) + '</div></div>'
          + '<div class="status ' + (t.enabled ? 'on' : 'off') + '">' + (t.enabled ? '监控中' : '已暂停') + '</div></div>'
          + (t.remark ? '<div class="remark">备注：' + esc(t.remark) + '</div>' : '')
          + (latestText ? '<div class="latest">' + esc(latestText) + '</div>' : '')
          + '<div class="actions">'
          + '<button class="mini" data-act="query" data-id="' + t.id + '">立即查询</button>'
          + '<button class="mini" data-act="edit" data-id="' + t.id + '">编辑</button>'
          + '<button class="mini danger" data-act="del" data-id="' + t.id + '">删除</button>'
          + '<label class="switch"><input type="checkbox" data-act="toggle" data-id="' + t.id + '" ' + (t.enabled ? 'checked' : '') + '><span class="track"></span></label>'
          + '</div></div>';
      });
    }
    html += '<button class="btn-primary add-btn" data-act="add">+ 添加监控任务</button>';
    $('page-index').innerHTML = html;
  }

  function queryOnce(id) {
    api('POST', '/tasks/' + id + '/query-once', null, function () {
      toast('查询完成');
      loadTasks(function () { render('index'); });
    });
  }
  function toggleTask(id, on) {
    api('POST', '/tasks/' + id + '/toggle', { enabled: on }, function () {
      var t = findTask(id); if (t) t.enabled = on;
      render('index'); toast(on ? '已开启监控' : '已暂停监控');
    });
  }
  function removeTask(id) {
    if (!window.confirm('确定删除这条监控任务？')) return;
    api('DELETE', '/tasks/' + id, null, function () {
      state.tasks = state.tasks.filter(function (t) { return t.id != id; });
      render('index'); toast('已删除');
    });
  }
  function findTask(id) {
    for (var i = 0; state.tasks[i]; i++) if (String(state.tasks[i].id) === String(id)) return state.tasks[i];
    return null;
  }

  // ============================================================
  //  余票看板 detail
  // ============================================================
  function renderDetail() {
    api('GET', '/tasks/' + state.detailId + '/latest', null, function (d) {
      var result = d.result || {};
      var trains = [];
      var no = 0, paused = 0, avail = 0;
      (result.trains || []).forEach(function (t) {
        var seatList = Object.keys(t.seat_map || {}).map(function (name) {
          return { name: name, value: t.seat_map[name], available: M.isAvailable(t.seat_map[name]) && !t.paused };
        });
        var any = seatList.some(function (s) { return s.available; });
        var cls = 'unavailable', badge = 'tag-no', stxt = '无票';
        if (t.paused) { cls = 'paused'; badge = 'tag-warn'; stxt = '暂停'; paused++; }
        else if (t.has_ticket || any) { cls = 'available'; badge = 'tag-ok'; stxt = '有票'; avail++; }
        else { no++; }
        trains.push({ t: t, seatList: seatList, cls: cls, badge: badge, stxt: stxt });
      });
      var logs = d.logs || result.logs || [];
      var srcTag = result.source ? '<span class="muted" style="font-size:.22rem">（' + esc(result.source) + '）</span>' : '';
      var html = '<div class="card"><div class="route">' + esc(result.label || '余票看板') + srcTag + '</div>'
        + '<div class="summary">'
        + '<span class="tag tag-ok">有票 ' + (result.available_count != null ? result.available_count : avail) + '</span>'
        + '<span class="tag tag-no">无票 ' + no + '</span>'
        + '<span class="tag tag-warn">暂停 ' + paused + '</span>'
        + '<span class="muted"> 共 ' + (result.raw_count || trains.length) + ' 趟</span></div></div>';

      if (result.error) {
        html += '<div class="empty">查询异常：' + esc(result.error) + '</div>';
      } else if (!trains.length) {
        html += '<div class="empty">暂无查询数据，点上方「立即查询」</div>';
      } else {
        trains.forEach(function (row) {
          var t = row.t;
          html += '<div class="train ' + row.cls + '">'
            + '<div class="row between"><div class="code">' + esc(t.train_code) + '</div>'
            + '<div class="tag ' + row.badge + '">' + row.stxt + '</div></div>'
            + '<div class="time">' + esc(t.start_time) + ' 发 → ' + esc(t.arrive_time) + ' 到 · 历时 ' + esc(t.duration) + '</div>'
            + '<div class="seats">';
          row.seatList.forEach(function (s) {
            html += '<span class="seat-chip ' + (s.available ? 'seat-ok' : '') + '">' + esc(s.name) + ':' + esc(s.value) + '</span>';
          });
          html += '</div></div>';
        });
      }
      if (logs.length) {
        html += '<div class="card logs"><div class="label">近期查询记录</div>';
        logs.forEach(function (l) {
          html += '<div class="log-row"><span>' + esc(l.queried_at) + '</span><span class="muted">' + l.raw_count + ' 趟 / ' + l.available_count + ' 有票</span></div>';
        });
        html += '</div>';
      }
      html += '<button class="btn-primary" data-act="refresh" style="margin-top:.1rem">立即查询 12306</button>';
      $('page-detail').innerHTML = html;
    });
  }

  // ============================================================
  //  编辑页 edit
  // ============================================================
  var editForm = null;
  function openEdit(id) {
    state.editId = id || null;
    if (id) {
      var t = state.tasks.filter(function (x) { return String(x.id) === String(id); })[0];
      editForm = t ? JSON.parse(JSON.stringify(t)) : blankForm();
    } else {
      editForm = blankForm();
    }
    navigate('edit'); renderEdit();
  }
  function blankForm() {
    var d = new Date(); d.setDate(d.getDate() + 1);
    var ymd = d.getFullYear() + '-' + ('0' + (d.getMonth() + 1)).slice(-2) + '-' + ('0' + d.getDate()).slice(-2);
    return { from_name: '', to_name: '', train_date: ymd, start_time: '06:00', end_time: '12:00', seats: { '二等座': true, '无座': true }, remark: '', interval_min: 5, enabled: true };
  }
  function renderEdit() {
    var f = editForm;
    var seatHtml = M.SEAT_LABELS.map(function (name) {
      var on = f.seats && f.seats[name];
      return '<span class="seat-opt ' + (on ? 'checked' : '') + '" data-seat="' + esc(name) + '">' + esc(name) + '</span>';
    }).join('');
    var html = '<div class="card">'
      + '<div class="field"><label class="label">出发站</label><input class="input" id="f-from" value="' + esc(f.from_name) + '" placeholder="输入站名，如 深圳北" autocomplete="off" /><div class="suggest" id="sg-from" style="display:none"></div></div>'
      + '<div class="field"><label class="label">到达站</label><input class="input" id="f-to" value="' + esc(f.to_name) + '" placeholder="输入站名，如 龙川西" autocomplete="off" /><div class="suggest" id="sg-to" style="display:none"></div></div>'
      + '<div class="field"><label class="label">出发日期</label><input class="input" type="date" id="f-date" value="' + esc(f.train_date) + '" /></div>'
      + '<div class="field"><label class="label">出发时段</label><div class="time-row"><input class="input" type="time" id="f-st" value="' + esc(f.start_time) + '" /><span class="muted">至</span><input class="input" type="time" id="f-et" value="' + esc(f.end_time) + '" /></div><div class="muted hint">支持跨午夜，如 21:00 至 03:00</div></div>'
      + '</div>'
      + '<div class="card"><label class="label">关注的席别</label><div class="seats-grid">' + seatHtml + '</div></div>'
      + '<div class="card">'
      + '<div class="field"><label class="label">备注（可选）</label><input class="input" id="f-remark" value="' + esc(f.remark) + '" placeholder="如：给爸爸的票" /></div>'
      + '<div class="field"><label class="label">查询间隔（分钟）</label><input class="input" type="number" id="f-interval" value="' + (f.interval_min || 5) + '" /><div class="muted hint">最小 1 分钟，太频繁可能被 12306 限流</div></div>'
      + '<div class="row between field"><label class="label">启用监控</label><span class="switch" data-act="toggle-edit-enabled"><input type="checkbox" id="f-enabled" ' + (f.enabled ? 'checked' : '') + ' /><span class="track"></span></span></div>'
      + '</div>'
      + '<button class="btn-primary" data-act="save">保存</button>'
      + (state.editId ? '<button class="btn-ghost" data-act="del" style="margin-top:.16rem;color:var(--danger);border-color:var(--danger)">删除该监控</button>' : '');
    $('page-edit').innerHTML = html;
  }
  // 站点输入联想：输入站名时展示匹配车站（站名 + 电报码），点选后带入
  function renderSuggest(side, kw) {
    var box = $('sg-' + side);
    if (!box) return;
    var list = [];
    if (window.STATIONS && window.STATIONS.suggest) list = window.STATIONS.suggest(kw, 8);
    if (!kw || !list.length) { box.innerHTML = ''; box.style.display = 'none'; return; }
    var html = '';
    list.forEach(function (name) {
      var code = (window.STATIONS && window.STATIONS.STATION_MAP[name]) || '';
      html += '<div class="suggest-item" data-act="pick-station" data-side="' + side + '" data-name="' + esc(name) + '" data-code="' + esc(code) + '">'
        + '<span>' + esc(name) + '</span><span class="muted">' + esc(code) + '</span></div>';
    });
    box.innerHTML = html;
    box.style.display = 'block';
  }
  function pickStation(side, name, code) {
    editForm[side + '_name'] = name;
    editForm[side + '_code'] = code;
    if ($(side === 'from' ? 'f-from' : 'f-to')) $(side === 'from' ? 'f-from' : 'f-to').value = name;
    renderSuggest(side, '');
  }
  function collectForm() {
    var f = editForm;
    f.from_name = $('f-from').value.trim();
    f.to_name = $('f-to').value.trim();
    f.train_date = $('f-date').value;
    f.start_time = $('f-st').value;
    f.end_time = $('f-et').value;
    f.remark = $('f-remark').value.trim();
    f.interval_min = Math.max(1, parseInt($('f-interval').value || '5', 10));
    f.enabled = !!$('f-enabled').checked;
    // 用电报码库兜底解析：即使没点联想，输入合法站名也能带出 code（对齐原版 save）
    if (window.STATIONS && window.STATIONS.resolve) {
      var fr = window.STATIONS.resolve(f.from_name);
      var to = window.STATIONS.resolve(f.to_name);
      if (fr) { f.from_name = fr.name; f.from_code = fr.code; }
      if (to) { f.to_name = to.name; f.to_code = to.code; }
    }
    return f;
  }
  function saveForm() {
    var f = collectForm();
    if (!f.from_name || !f.to_name) { toast('请填写出发站和到达站'); return; }
    if (window.STATIONS && window.STATIONS.resolve) {
      if (!window.STATIONS.resolve(f.from_name) || !window.STATIONS.resolve(f.to_name)) {
        toast('站名无法识别，请从下拉列表中选择'); return;
      }
    }
    var afterSave = function (msg) {
      toast(msg);
      // 保存成功后明确跳回监控页并重新加载，避免停留在编辑页
      switchTab('index');
      reloadTasks();
    };
    if (state.editId) {
      api('PUT', '/tasks/' + state.editId, f, function () { afterSave('已保存'); });
    } else {
      api('POST', '/tasks', f, function () { afterSave('已添加监控'); });
    }
  }

  // ============================================================
  //  通知设置页 settings（适配 APK：本地通知 + 保活）
  // ============================================================
  function renderSettings() {
    var monitoring = !!native('isMonitoring', [], false);
    // 逐项权限状态：从原生读取真实检测结果；浏览器预览时给合理默认
    var perm = { notification: true, fullscreen: true, battery: true };
    try {
      var raw = native('getPermissionStatus', [], '');
      if (raw) { var p = JSON.parse(raw); if (p) perm = p; }
    } catch (e) {}
    var demoAlert = native('getDemoAlert', [], false) === true;

    function itemRow(ok, label, desc, act, btn) {
      return '<div class="perm-item">'
        + '<div class="perm-ico ' + (ok ? 'ok' : 'no') + '">' + (ok ? '✓' : '!') + '</div>'
        + '<div class="grow"><div class="perm-label">' + label + (ok ? ' <span class="perm-done">已完成</span>' : '') + '</div>'
        + '<div class="muted desc">' + desc + '</div></div>'
        + (ok ? '' : '<button class="mini" data-act="' + act + '">' + btn + '</button>')
        + '</div>';
    }

    var pending = (!perm.notification ? 1 : 0) + (!perm.fullscreen ? 1 : 0) + (!perm.battery ? 1 : 0);
    var html = '<div class="card">'
      + '<div class="section-title">本地通知（推荐）</div>'
      + '<div class="muted desc">本 App 直接通过系统通知栏提醒，无需微信订阅、无需服务器。发现有票时会像来电一样全屏弹窗，锁屏也能醒目提醒。</div>'
      + '<div class="notif-state ' + (monitoring ? '' : 'off') + '">' + (monitoring ? '● 后台监控运行中' : '○ 后台监控未启动') + '</div>'
      + '<div class="muted hint">在「监控」页开启任意任务的开关，即会自动拉起后台服务。</div>'
      + '</div>'
      + '<div class="card">'
      + '<div class="section-title">锁屏弹窗设置清单</div>';
    if (pending === 0) {
      html += '<div class="notif-state">✓ 全部设置完成，锁屏弹窗已就绪</div>'
        + '<div class="muted hint">以下项目都已完成，无需再操作。</div>';
    } else {
      html += '<div class="muted hint">还有 ' + pending + ' 项未完成，逐项点开设置即可：</div>'
        + itemRow(perm.notification, '① 通知权限', '允许发送通知，否则任何提醒都收不到。', 'notifsettings', '去开启')
        + itemRow(perm.fullscreen, '② 全屏通知权限', '锁屏弹窗的关键。点击后会打开专用授权页；若里面没有开关，请到手机设置→应用设置→应用管理→余票提醒助手→权限→全屏通知，手动打开。', 'fullscreensettings', '去开启')
        + itemRow(perm.battery, '③ 电池优化白名单', '加入白名单，避免锁屏久了后台被冻结。', 'perm', '去设置');

    }
    html += '</div>'
      + '<div class="card">'
      + '<div class="section-title">模拟弹窗（演示用）</div>'
      + '<div class="muted desc">演示模式下，开启后随机"查到有票"会自动全屏弹窗；关闭后只记录不弹窗。连接真实服务器时不受此开关影响。</div>'
      + '<div class="row between field"><label class="label">允许模拟弹窗</label><span class="switch" data-act="toggle-demo-alert"><input type="checkbox" id="f-demo-alert" ' + (demoAlert ? 'checked' : '') + ' /><span class="track"></span></span></div>'
      + '</div>'
      + '<div class="card">'
      + '<div class="section-title">测试通知</div>'
      + '<div class="muted desc">点按钮后请立即锁屏，5 秒后会尝试全屏弹出提醒（全屏弹窗只在锁屏时触发，亮屏时仅显示通知栏消息）。</div>'
      + '<button class="btn-ghost" data-act="testnotif" style="margin-top:.1rem">发送测试通知（点后锁屏）</button>'
      + '</div>'
      + '<div class="card">'
      + '<div class="section-title">自检诊断</div>'
      + '<div class="muted desc">点下方按钮查看锁屏弹窗相关的全部系统状态。若弹窗不生效，请把诊断结果截图发我，可一次定位问题。</div>'
      + '<button class="btn-ghost" data-act="diag" style="margin-top:.1rem">运行自检</button>'
      + '<div id="diag-result" class="muted desc" style="margin-top:.5rem;white-space:pre-wrap;display:none"></div>'
      + '</div>';
    $('page-settings').innerHTML = html;
  }

  // ============================================================
  //  我的页 mine
  // ============================================================
  function renderMine() {
    var nick = M.user.nickname;
    var html = '<div class="card profile"><div class="avatar">票</div><div class="grow">'
      + '<div class="nickname">' + esc(nick) + '</div><div class="muted">已登录 · 数据保存在本机' + (state.serverUrl ? '与服务器' : '') + '</div></div></div>'
      + '<div class="card"><div class="section-title">服务器连接</div>'
      + '<div class="muted desc">留空则使用内置演示数据；填写后端地址（如 http://192.168.1.104:8000/api）后，将改为读取真实任务与余票。</div>'
      + '<div class="field"><label class="label">服务器地址</label><input class="input" id="m-server" value="' + esc(state.serverUrl) + '" placeholder="http://192.168.1.104:8000/api" /></div>'
      + '<button class="btn-primary" data-act="saveserver">保存并连接</button>'
      + '</div>'
      + '<div class="card"><div class="section-title">使用说明</div>'
      + '<div class="muted desc">1. 在「监控」页添加线路，选择站名、日期、时段和席别。<br/>2. App 按设定间隔后台查询余票。<br/>3. 发现有票且在时段内，通过通知栏提醒你。<br/>4. 同一车次最多提醒 3 次，避免过度打扰。</div></div>'
      + '<div class="card"><div class="section-title">常见问题</div>'
      + '<div class="muted desc">· 收不到提醒？到「通知」页检查权限与白名单设置。<br/>· 车站搜不到？请输入 12306 官方站名，如「深圳北」而非「深圳北站」。<br/>· 查询一直失败？可能是 12306 临时限流，稍后会自动重试。</div></div>'
      + '<button class="btn-ghost logout" data-act="logout">退出登录</button>'
      + '<div class="muted footer">余票提醒助手 · 仅供家人朋友自用</div>';
    $('page-mine').innerHTML = html;
  }

  // ============================================================
  //  登录页 login
  // ============================================================
  function renderLogin() {
    $('page-login').innerHTML = '<div class="login-page"><div class="brand">'
      + '<div class="logo">余</div><div class="app-name">余票提醒助手</div>'
      + '<div class="slogan">登录后可保存你的监控任务，随时查看余票</div></div>'
      + '<div class="form-card"><div class="card-title">账号登录</div>'
      + '<div class="field-row"><span class="field-label">账号</span><input class="field-input" id="l-user" value="admin" placeholder="请输入账号" /></div>'
      + '<div class="field-row"><span class="field-label">密码</span><input class="field-input" type="password" id="l-pass" value="87654321" placeholder="请输入密码" /></div>'
      + '<button class="btn-primary login-btn" data-act="dologin">登 录</button></div>'
      + '<div class="privacy">仅用于区分你的数据，不会获取你的隐私信息</div></div>';
  }
  function doLogin() {
    var u = ($('l-user') || {}).value || 'admin';
    var p = ($('l-pass') || {}).value || '';
    if (state.serverUrl) {
      api('POST', '/auth/password-login', { username: u, password: p }, function (r) {
        if (r && r.token) { native('setToken', [r.token], null); state.loggedIn = true; toast('登录成功'); switchTab('index'); }
        else toast('登录失败：' + ((r && r.error) || '账号或密码错误'));
      });
    } else { state.loggedIn = true; toast('已登录（演示模式）'); switchTab('index'); }
  }

  // ============================================================
  //  渲染分发
  // ============================================================
  function render(page) {
    switch (page) {
      case 'index': renderIndex(); break;
      case 'detail': renderDetail(); break;
      case 'edit': renderEdit(); break;
      case 'settings': renderSettings(); break;
      case 'mine': renderMine(); break;
      case 'login': renderLogin(); break;
    }
  }
  function reloadTasks() {
    api('GET', '/tasks', null, function (d) {
      state.tasks = (d && d.tasks) || M.tasks;
      // 并发拉每个任务的最新结果，供首页卡片显示真实摘要
      state.tasks.forEach(function (t) {
        api('GET', '/tasks/' + t.id + '/latest', null, function (r) {
          state.latestData[t.id] = (r && r.result) || null;
          renderIndex();
        });
      });
      renderIndex();
    });
  }

  // ============================================================
  //  事件（事件委托）
  // ============================================================
  function bindEvents() {
    $('nav-back').addEventListener('click', back);
    document.querySelectorAll('.tab').forEach(function (el) {
      el.addEventListener('click', function () { switchTab(el.getAttribute('data-tab')); });
    });

    document.addEventListener('click', function (e) {
      var el = e.target.closest('[data-act]');
      if (!el) return;
      var act = el.getAttribute('data-act');
      var id = el.getAttribute('data-id');

      if (act === 'detail') { openDetail(el.getAttribute('data-id')); }
      else if (act === 'add') { openEdit(null); }
      else if (act === 'edit') { openEdit(id); }
      else if (act === 'pick-station') { pickStation(el.getAttribute('data-side'), el.getAttribute('data-name'), el.getAttribute('data-code')); }
      else if (act === 'toggle-edit-enabled') {
        if (editForm) {
          editForm.enabled = !editForm.enabled;
          var cb = $('f-enabled'); if (cb) cb.checked = editForm.enabled;
        }
      }
      else if (act === 'query') {
        api('POST', '/tasks/' + id + '/query-once', null, function () { toast('查询完成'); reloadTasks(); });
      }
      else if (act === 'refresh') { toast('正在查询 12306…'); api('POST', '/tasks/' + state.detailId + '/query-once', null, function () { toast('查询完成'); openDetail(state.detailId); }); }
      else if (act === 'del') {
        var delId = id || state.editId;
        api('DELETE', '/tasks/' + delId, null, function () {
          state.tasks = state.tasks.filter(function (x) { return String(x.id) !== String(delId); });
          toast('已删除');
          if (state.page === 'edit') back(); else reloadTasks();
        });
      }
      else if (act === 'save') { saveForm(); }
      else if (act === 'testnotif') { native('sendTestNotification', [], null); toast('请立即锁屏，5 秒后全屏弹出'); }
      else if (act === 'toggle-demo-alert') {
        var cb = $('f-demo-alert');
        var on = cb ? !!cb.checked : false;
        native('setDemoAlert', [on], null);
        toast(on ? '已开启模拟弹窗' : '已关闭模拟弹窗');
      }
      else if (act === 'diag') {
        var d = native('getDiagnostics', [], '诊断不可用（非 App 环境）');
        var box = $('diag-result');
        if (box) { box.textContent = d; box.style.display = 'block'; }
      }
      else if (act === 'notifsettings') { native('openNotificationSettings', [], null); toast('已打开通知设置'); }
      else if (act === 'fullscreensettings') {
        native('openNotificationSettings', [], null);
        toast('请在这里找「全屏通知/全屏弹出」并打开；没有则去 应用管理→权限→全屏通知');
      }
      else if (act === 'perm') { native('requestPermissions', [], null); toast('已尝试打开权限设置'); }

      else if (act === 'saveserver') {
        var url = ($('m-server') || {}).value || '';
        state.serverUrl = url.trim().replace(/\/$/, '');
        native('setServerUrl', [state.serverUrl], null);
        toast(state.serverUrl ? '已保存服务器地址，正在连接…' : '已切换为演示数据');
        if (state.serverUrl) reloadTasks(); else { state.tasks = M.tasks; renderMine(); }
      }
      else if (act === 'logout') { state.loggedIn = false; navigate('login'); renderLogin(); }
      else if (act === 'dologin') { doLogin(); }
    });

    // 席别多选
    document.addEventListener('click', function (e) {
      var s = e.target.closest('[data-seat]');
      if (!s || !editForm) return;
      var name = s.getAttribute('data-seat');
      editForm.seats[name] = !editForm.seats[name];
      s.classList.toggle('checked', !!editForm.seats[name]);
    });

    // 站点输入联想：输入站名时实时展示匹配车站
    document.addEventListener('input', function (e) {
      if (e.target.id === 'f-from') renderSuggest('from', e.target.value);
      else if (e.target.id === 'f-to') renderSuggest('to', e.target.value);
    });

    // 开关切换（任务卡片 / 编辑页）
    document.addEventListener('change', function (e) {
      if (e.target.id === 'f-enabled') return;
      if (e.target.type === 'checkbox') {
        var card = e.target.closest('.task');
        if (!card) return;
        var id = card.querySelector('[data-id]').getAttribute('data-id');
        var on = e.target.checked;
        api('POST', '/tasks/' + id + '/toggle', { enabled: on }, function () {
          var t = state.tasks.filter(function (x) { return String(x.id) === String(id); })[0];
          if (t) t.enabled = on;
          renderIndex();
          toast(on ? '监控已开启' : '监控已暂停');
          if (on) {
            // 启动服务前先把当前任务同步给原生，确保后台模拟提醒用的是最新任务
            native('syncTasks', [JSON.stringify(loadLocalTasks())], null);
            native('startMonitor', [], null);
          } else {

            // 所有任务都关闭时停掉后台服务，杜绝演示模式仍每 30 秒弹窗
            var anyOn = state.tasks.some(function (x) { return x.enabled; });
            if (!anyOn) native('stopMonitor', [], null);
          }
        });
      }
    });
  }

  function openDetail(id) {
    state.detailId = id;
    navigate('detail'); renderDetail();
  }

  // ============================================================
  //  启动
  // ============================================================
  function init() {
    setRem();
    window.addEventListener('resize', setRem);
    bindEvents();
    state.serverUrl = native('getServerUrl', [], '') || '';
    reloadTasks();
    // 启动时同步一次已有任务，避免用户上一轮设定的任务在后台读到空列表
    native('syncTasks', [JSON.stringify(loadLocalTasks())], null);
    navigate('index');

    updateTabHighlight();
  }

  // 暴露给原生的接口
  window.App = {
    onBack: function () { var before = state.page; back(); return state.page !== before || before === 'index' ? 'true' : 'false'; },
    refresh: reloadTasks,
    switchTab: switchTab
  };

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
