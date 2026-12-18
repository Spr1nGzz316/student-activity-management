# 最后一个报名名额

这里是本机独立版，不是雨云管理工作台的「并发演示」，本目录不会随网站部署。只使用新建的本机隔离库和虚构参与者，不连接真实活动，也不请求地图。

## Windows 启动

使用 **PowerShell 7（pwsh，已在 7.6 验证）**，不使用 Windows PowerShell 5.1。需要 JDK 17、MySQL 8、Node.js、前端依赖及后端 JAR。若项目已能在本机运行，通常已具备这些依赖。首次在 `frontend` 运行 `npm ci`，在 `backend` 运行 `./mvnw.cmd -DskipTests package`。从项目根目录运行：

```powershell
./frontend/concurrency-demo/start-isolated.ps1
```

如果 MySQL 不在默认目录，用 `-MySqlBin` 指向含 `mysqld.exe`、`mysql.exe` 的目录；可用 `-JarPath` 指向已构建的本项目 JAR。如果端口冲突，用 `-DbPort`、`-ApiPort`、`-DemoPort` 指定三个不同的空闲本机端口。本机版核验后自动清理本轮，按 Ctrl+C 停止，不影响原本运行的服务。临时测试数据不用于生产。

## 投屏讲法

1. 在电脑浏览器打开 http://127.0.0.1:5198/，点「准备演示」。告诉观众：“活动上限 2 人，已经报名 1 人，只剩一个名额。”
2. 点「同时提交」。双方都有独立会话，两条真实请求都发出后才等待。谁先抢到不是预设；预期是一个 **201（空响应体）**，一个 **409（报名人数已满）**，两侧分别显示耗时。
3. 读最后一行：管理员接口回读 **2/2**，保留原参与者，甲乙恰好一人进名单。这里回读的是管理接口，不是直接查询数据库。测试活动已软删除后可点「重新准备」。

讲代码时区分两个机制：`PublicActivityController` 进入 `ActivityService.register`，`ActivityMapper` 的 `FOR UPDATE` 将同一活动的名额检查与写入串起来；`database/schema.sql` 的 `UNIQUE(activity_id, phone)` 负责同一个手机号不能重复报名，不负责不同人争抢最后一个名额。

## 复验

安装了 Chrome 的情况下，将启动命令加 `-Smoke`。自动运行两轮并检查状态、管理员回读、清理、投屏和窄屏。截图写入 `frontend/coverage/concurrency-demo/`。如果已经启动了独立测试 API，也可以按 `server.mjs` 提示设置本机地址、隔离标志和临时管理员密码；没有隔离测试库就不要用这种方式。
