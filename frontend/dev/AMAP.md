# 管理端地图选点：仅限本机课程测试

雨云生产包只提供“使用当前位置”和“手动输入坐标”，不会加载地图或放宽 CSP。不向手机签到页注入地图。需要真实高德服务时，先确认应用、许可、配额与来源限制适用于这次本机测试；不要为此新建应用、申请付费服务或把密钥贴到聊天、源码、截图或日志里。

## 本地启用

先启动已迁移的本机后端（默认 8085），停掉占用 5173 的旧前端。在 `frontend` 目录新开一个 PowerShell 窗口，只在该进程中临时设置环境变量。下列指令分别弹出两次隐藏输入，在提示出现后粘贴现有应用的 **Web 端 JS API Key** 与配套**安全密钥**。不需要写任何配置文件。

```powershell
try {
    $env:ACTIVITY_AMAP_WEB_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'Web Key' -AsSecureString)).Password
    $env:ACTIVITY_AMAP_SECURITY_CODE = [System.Net.NetworkCredential]::new('', (Read-Host '安全密钥' -AsSecureString)).Password
    $env:ACTIVITY_AMAP_ENABLED = '1'
    npm.cmd run dev
} finally {
    Remove-Item Env:ACTIVITY_AMAP_ENABLED, Env:ACTIVITY_AMAP_WEB_KEY, Env:ACTIVITY_AMAP_SECURITY_CODE -ErrorAction SilentlyContinue
}
```

使用本机 Chrome 打开 http://127.0.0.1:5173/，登录管理员，进入已发布活动的“签到管理”（已开启时先点“修改设置”）。点击“地图选点”后才会请求高德。输入城市、校区和建筑名搜索，再选中结果或在图上点选。修改签到半径，确认蓝色圆覆盖会场后保存。若地图不可用，可直接定位或展开手动输入。结束后停止前端并关闭这个终端。普通启动不启用地图。

- 本机开发代理仅接收回环地址、同源、已登录管理员的请求。Web Key 由本机运行环境提供，展开地图后在浏览器中可见。安全密钥由服务端加入高德请求；不使用 `VITE_` 前缀，不转发业务 Cookie。只为地点搜索和坐标转换开放指定路径，不提供通用转发。
- 如果将来改为线上启用，须先评估高德公开使用许可、配额、香港代理计费和白名单，再单独实现生产侧授权代理、来源约束和 CSP。仅给雨云设置环境变量不会开启此功能。

## 坐标边界和验收

数据库、浏览器定位和手工输入都按十进制度 WGS-84 处理，保留原有活动的数据含义。选中地点前，初始地图的可见中心不作为现场位置。地图与搜索结果使用 GCJ-02，经纬度传入地图的顺序是经度在前、纬度在后。

- 回显从草稿的 WGS-84 调用高德 `convertFrom(..., 'gps', ...)`，只用于描点，不会重写草稿。
- 地图点击和地点搜索产生 GCJ-02。官方接口只提供正向转换，这里用最多 4 次正向计算修正候选 WGS-84，正向回验每轴偏差不超过 0.000002 度才采用，保留 6 位小数。不收敛或失败时继续使用原位置。**这个阈值是计算误差，不是手机定位精度。**
- 参与者仍以报名手机号和浏览器的原始定位提交，服务端只计算到中心的距离，不存参与者坐标，不将其上传给高德。若实际手机浏览器返回偏移坐标，先确认浏览器行为和定位精度，不要给所有旧记录追加偏移。

`node test-checkin-map.mjs` 在本地临时端口启用模拟后端和模拟地图，验证搜索、选点、半径、草稿、异常回退以及移动端布局；不使用真实密钥。真实联调时另选一场专用测试活动，用同一地点比较地图选点与现场浏览器定位，检查半径内通过及半径外拒绝。手机需要能访问有受信任 HTTPS 证书的测试站，不能把电脑的回环地址当作手机入口。未完成这两项以前，不应将模拟测试结果写成真机或高德实测。

参考：[高德 JS API 的加载](https://lbs.amap.com/api/javascript-api-v2/guide/abc/load) · [安全密钥代理](https://lbs.amap.com/api/javascript-api-v2/guide/abc/jscode) · [地点搜索](https://lbs.amap.com/api/javascript-api-v2/tutorails/search-poi) · [坐标转换](https://lbs.amap.com/api/javascript-api-v2/guide/transform/convertfrom)
