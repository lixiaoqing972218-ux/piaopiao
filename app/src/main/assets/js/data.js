/* 内置演示数据：字段结构完全对齐后端 FastAPI 返回，内容真实、离线也能看到"正确的显示"。
   一旦在「我的」页配置服务器地址，界面会自动改走真实后端接口。 */
(function () {
  // 席别展示顺序（与小程序 utils/util.js 一致）
  var SEAT_LABELS = ['商务座', '特等座', '一等座', '二等座', '软卧', '硬卧', '高级软卧', '动卧', '硬座', '无座'];

  // 12306 有票判定：非 *、--、无、候补、空 即视为有票
  function isAvailable(v) {
    return !!v && v !== '*' && v !== '--' && v !== '无' && v !== '候补';
  }

  function seatsText(seats) {
    var names = SEAT_LABELS.filter(function (k) { return seats && seats[k]; });
    return names.length ? names.join('/') : '未选席别';
  }

  var tasks = [
    {
      id: 1,
      from_name: '深圳北', to_name: '上海虹桥',
      from_code: 'IOQ', to_code: 'AOH',
      train_date: '2026-12-20',
      start_time: '07:00', end_time: '12:00',
      seats: { '一等座': true, '二等座': true, '无座': true },
      remark: '周末出差，尽量上午到',
      enabled: true, interval_min: 5
    },
    {
      id: 2,
      from_name: '深圳北', to_name: '广州南',
      from_code: 'IOQ', to_code: 'IZQ',
      train_date: '2026-12-21',
      start_time: '08:00', end_time: '10:00',
      seats: { '二等座': true, '无座': true },
      remark: '',
      enabled: true, interval_min: 3
    },
    {
      id: 3,
      from_name: '北京南', to_name: '上海虹桥',
      from_code: 'VNP', to_code: 'AOH',
      train_date: '2026-12-22',
      start_time: '09:00', end_time: '14:00',
      seats: { '商务座': true, '二等座': true },
      remark: '备选线路',
      enabled: false, interval_min: 10
    }
  ];

  var latest = {
    '1': {
      label: '深圳北 → 上海虹桥 · 12-20',
      error: null, raw_count: 6, available_count: 3, no_count: 2, paused_count: 1,
      trains: [
        { train_code: 'G101', start_time: '07:32', arrive_time: '12:31', duration: '4小时59分', from_station: '深圳北', to_station: '上海虹桥', has_ticket: true, paused: false, seat_map: { '商务座': '--', '一等座': '无', '二等座': '有', '无座': '有' } },
        { train_code: 'G103', start_time: '08:05', arrive_time: '13:02', duration: '4小时57分', from_station: '深圳北', to_station: '上海虹桥', has_ticket: true, paused: false, seat_map: { '商务座': '2', '一等座': '5', '二等座': '有', '无座': '有' } },
        { train_code: 'D301', start_time: '09:10', arrive_time: '15:40', duration: '6小时30分', from_station: '深圳北', to_station: '上海虹桥', has_ticket: false, paused: true, seat_map: { '二等座': '*', '无座': '*' } },
        { train_code: 'G105', start_time: '10:00', arrive_time: '14:55', duration: '4小时55分', from_station: '深圳北', to_station: '上海虹桥', has_ticket: false, paused: false, seat_map: { '商务座': '无', '一等座': '无', '二等座': '无', '无座': '无' } },
        { train_code: 'G107', start_time: '11:20', arrive_time: '16:18', duration: '4小时58分', from_station: '深圳北', to_station: '上海虹桥', has_ticket: false, paused: false, seat_map: { '二等座': '*', '一等座': '候补' } },
        { train_code: 'G109', start_time: '11:58', arrive_time: '16:50', duration: '4小时52分', from_station: '深圳北', to_station: '上海虹桥', has_ticket: true, paused: false, seat_map: { '商务座': '--', '一等座': '3', '二等座': '有', '无座': '有' } }
      ],
      logs: [
        { id: 101, queried_at: '12-19 00:52', raw_count: 6, available_count: 3 },
        { id: 100, queried_at: '12-19 00:47', raw_count: 6, available_count: 2 },
        { id: 99, queried_at: '12-19 00:42', raw_count: 6, available_count: 2 },
        { id: 98, queried_at: '12-19 00:37', raw_count: 6, available_count: 1 }
      ]
    },
    '2': {
      label: '深圳北 → 广州南 · 12-21',
      error: null, raw_count: 5, available_count: 4, no_count: 1, paused_count: 0,
      trains: [
        { train_code: 'G6201', start_time: '08:15', arrive_time: '09:02', duration: '47分', from_station: '深圳北', to_station: '广州南', has_ticket: true, paused: false, seat_map: { '二等座': '有', '无座': '有', '一等座': '8' } },
        { train_code: 'G6203', start_time: '08:40', arrive_time: '09:28', duration: '48分', from_station: '深圳北', to_station: '广州南', has_ticket: true, paused: false, seat_map: { '二等座': '有', '一等座': '有' } },
        { train_code: 'G6205', start_time: '09:05', arrive_time: '09:52', duration: '47分', from_station: '深圳北', to_station: '广州南', has_ticket: true, paused: false, seat_map: { '二等座': '3', '无座': '有' } },
        { train_code: 'G6207', start_time: '09:30', arrive_time: '10:18', duration: '48分', from_station: '深圳北', to_station: '广州南', has_ticket: false, paused: false, seat_map: { '二等座': '无', '无座': '无' } },
        { train_code: 'G6211', start_time: '10:10', arrive_time: '10:57', duration: '47分', from_station: '深圳北', to_station: '广州南', has_ticket: true, paused: false, seat_map: { '二等座': '有', '一等座': '2' } }
      ],
      logs: [
        { id: 88, queried_at: '12-19 00:51', raw_count: 5, available_count: 4 },
        { id: 87, queried_at: '12-19 00:48', raw_count: 5, available_count: 4 }
      ]
    },
    '3': {
      label: '北京南 → 上海虹桥 · 12-22',
      error: null, raw_count: 4, available_count: 1, no_count: 3, paused_count: 0,
      trains: [
        { train_code: 'G1', start_time: '09:00', arrive_time: '13:28', duration: '4小时28分', from_station: '北京南', to_station: '上海虹桥', has_ticket: true, paused: false, seat_map: { '商务座': '--', '一等座': '无', '二等座': '1' } },
        { train_code: 'G3', start_time: '10:00', arrive_time: '14:28', duration: '4小时28分', from_station: '北京南', to_station: '上海虹桥', has_ticket: false, paused: false, seat_map: { '二等座': '无', '一等座': '无' } },
        { train_code: 'G5', start_time: '11:00', arrive_time: '15:37', duration: '4小时37分', from_station: '北京南', to_station: '上海虹桥', has_ticket: false, paused: false, seat_map: { '二等座': '候补' } },
        { train_code: 'G7', start_time: '12:00', arrive_time: '16:36', duration: '4小时36分', from_station: '北京南', to_station: '上海虹桥', has_ticket: false, paused: false, seat_map: { '二等座': '*' } }
      ],
      logs: [
        { id: 70, queried_at: '12-18 22:10', raw_count: 4, available_count: 1 }
      ]
    }
  };

  window.MOCK = {
    user: { username: 'admin', nickname: '余票用户' },
    SEAT_LABELS: SEAT_LABELS,
    isAvailable: isAvailable,
    seatsText: seatsText,
    tasks: tasks,
    latest: latest
  };
})();
