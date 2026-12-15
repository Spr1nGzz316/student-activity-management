# 高校学生活动管理系统

管理员可以创建、查询、编辑、发布和删除活动。参与者通过宣传页查看时间、地点和附件，点击按钮或扫码即可报名。管理员可在现场投屏展示二维码，并通过报名名单核对参与情况。[数据库脚本](database/schema.sql) 定义了 8 张表，现场签到功能待开发。

[本地运行](#本地运行) · [登录流程](#登录流程) · [活动与报名](#活动与报名) · [本地验收](#本地验收) · [云端部署](#云端部署) · [更新与停用](#更新与停用)

## 本地运行

开发环境使用 JDK 17、MySQL 8、Node.js 24 和 npm。后端使用项目自带的 Maven Wrapper。前端和后端默认只监听本机。

### 首次配置

1. 在 MySQL 中创建字符集为 `utf8mb4` 的空库 `student_activity_management`。选中该库，执行一次 [database/schema.sql](database/schema.sql)。
2. 创建本机数据库用户 `activity_app`，仅授予该库的 `SELECT`、`INSERT`、`UPDATE` 和 `DELETE` 权限。
3. 将 [backend/application-example.properties](backend/application-example.properties) 复制为同目录下的 `application-local.properties`。在 `spring.datasource.password` 中填写数据库密码，在 `app.initial-password` 中设置独立的管理员初始密码，至少 12 个字符，按 UTF-8 编码不超过 72 字节。

后端首次启动时会创建管理员 `admin`，并在数据库中保存 BCrypt 哈希。妥善保存密码后，可以移除本地配置中的 `app.initial-password`。修改该配置不会重置已有账号的密码。

### 启动项目

Windows 下可在项目根目录分别运行 [start-backend.cmd](start-backend.cmd) 和 [start-frontend.cmd](start-frontend.cmd)。也可以从项目根目录打开两个 PowerShell 终端，分别执行以下命令。

**终端一 · 启动后端**

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

**终端二 · 启动前端**

```powershell
cd frontend
npm ci
npm run dev
```

后端显示 `Started ActivityApplication` 且前端启动后，打开 [本地登录页](http://127.0.0.1:5173/)。如果端口被占用，先检查是否已经启动过服务。停止时在两个终端分别按 `Ctrl+C`。

## 登录流程

本地开发时，Vite 将 `/api` 请求转发到 `127.0.0.1:8085`。云端由 Nginx 将相同路径转发到后端容器。两种环境下，前端使用同一组接口。

1. [App.vue](frontend/src/App.vue) 中的 `signIn` 读取登录表单并调用 [auth.js](frontend/src/auth.js) 中的 `login`。
2. 前端通过 `GET /api/auth/csrf` 向 [AuthController](backend/src/main/java/org/xd/activity/AuthController.java) 获取当前会话的 CSRF 令牌。
3. 前端向 `POST /api/auth/login` 提交 `username` 和 `password`，在请求头 `X-CSRF-TOKEN` 中携带令牌。[SecurityConfig](backend/src/main/java/org/xd/activity/SecurityConfig.java) 配置的 Spring Security 过滤器接收请求。
4. [AdminService](backend/src/main/java/org/xd/activity/AdminService.java) 调用 [AdminMapper](backend/src/main/java/org/xd/activity/AdminMapper.java) 的 `findHash`，通过 MyBatis 查询管理员表。Spring Security 用 BCrypt 校验密码。成功时建立会话并返回 `204`，账号或密码错误返回 `401`，缺少有效令牌返回 `403`。
5. 登录成功或刷新页面后，前端调用 `GET /api/auth/me` 获取账号和显示名称。未登录时返回 `401`。
6. 退出时，前端重新获取令牌并提交 `POST /api/auth/logout`。后端使会话失效并清除会话 Cookie。会话保存在后端内存中，重启后需要重新登录。

## 活动与报名

1. 登录后点击“创建活动”，填写基本信息、报名截止时间和人数上限。保存后为“未发布”。点击活动名称查看详情。可按名称关键词、类型、状态和活动开始日期组合查询，日期范围包含首尾两天，每页 8 条。
2. 点击“发布”，确认宣传页失效时间，默认为活动结束时间。管理员可以从“分享”中切换下表中的两个入口。复制的链接、二维码、保存的分享图和投屏内容都会跟随当前选择。
3. 参与者无需注册，填写姓名、手机号和学院即可报名。按北京时间判断活动状态。报名截止或满员后停止接受报名，宣传页在有效期内仍可查看。宣传页过期后，公开详情、附件和报名均不可用。
4. 已发布活动可查看“报名名单”，按姓名、学院、完整手机号或尾号后四位查询。名单按报名时间倒序分页，展示姓名、学院、打码后的手机号和报名时间。手机号仅用于精确查找，不通过名单接口返回完整号码。
5. 编辑已发布的活动会更新原链接，保留报名记录。人数上限不能调低到已报名人数以下。删除前会要求确认，删除后原链接立即失效。数据库使用软删除，保留历史记录和关联附件。

| 分享方式 | 手机打开的页面 | 适用场合 |
| --- | --- | --- |
| 宣传页 | `/events/{code}` | 查看时间、地点、简介和附件，再点击“立即报名”或扫码报名 |
| 直接报名 | `/events/{code}/register` | 已了解活动，直接填写报名信息 |

“保存分享图”在浏览器内生成带活动信息和二维码的 PNG 图片。活动改期后原二维码仍有效，需要重新保存图片才能更新图上的时间和地点。跨设备扫码请使用已部署的 HTTPS 站点，本地链接里的 `127.0.0.1` 只指向当前设备。

“投屏展示”打开独立的[展示页](frontend/src/ActivityDisplay.vue)。页面可见时每 8 秒刷新人数和状态，不展示报名人的个人信息。直接报名模式下，满员后隐藏二维码，增加名额后可恢复。服务端在每次提交时重新校验剩余名额。

[管理页面](frontend/src/Workspace.vue) 和 [公开页面](frontend/src/PublicActivity.vue) 通过 [接口封装](frontend/src/activities.js) 发起请求。写操作都携带当前会话的 CSRF 令牌。

| 用途 | 接口 |
| --- | --- |
| 列表、类型、详情 | `GET /api/activities`、`GET /api/activities/types`、`GET /api/activities/{id}` |
| 创建、编辑、删除 | `POST /api/activities`、`PUT /api/activities/{id}`、`DELETE /api/activities/{id}` |
| 发布 | `POST /api/activities/{id}/publish` |
| 管理员查看名单 | `GET /api/activities/{id}/registrations?page=1` |
| 管理员搜索名单 | `POST /api/activities/{id}/registrations/search`，请求体包含 `keyword` 和 `page`，手机号不放入 URL |
| 查看公开详情、报名 | `GET /api/public/activities/{code}`、`POST /api/public/activities/{code}/registrations` |

[ActivityService](backend/src/main/java/org/xd/activity/ActivityService.java) 在同一事务内锁定活动行，检查状态、重复报名和剩余名额。报名表的 `(activity_id, phone)` 唯一约束防止同一手机号重复报名。[列表查询](backend/src/main/resources/org/xd/activity/ActivityMapper.xml) 直接统计报名记录。

每场活动最多 4 个附件，支持 PDF、JPG 和 PNG，单个不超过 5 MB。默认保存在后端工作目录的 `uploads/` 下，可用 `APP_UPLOAD_DIR` 指定目录。文件通过接口下载，不直接对外暴露存储目录。

## 本地验收

从项目根目录运行后端单元测试和 MySQL 集成测试。集成测试需要已初始化的本地库和管理员，测试事务会回滚。

```powershell
cd backend
.\mvnw.cmd "-Dtest=ActivityValidationTest,ActivityServiceIT" test
cd ..
```

启动前后端后，在装有 Chrome 的电脑上从项目根目录运行以下命令。

```powershell
cd frontend
node test-login.mjs
node test-activities.mjs
cd ..
```

[登录测试](frontend/test-login.mjs) 覆盖匿名访问、令牌、登录、刷新、退出和旧会话失效。[活动测试](frontend/test-activities.mjs) 创建独立测试活动，验证附件回滚、筛选、发布、两种分享图的二维码、手机布局、并发报名、名单访问权限、实时投屏、修改和删除。结束时会软删除本轮测试活动，历史记录仍保留。

本地测试优先读取环境变量 `ADMIN_TEST_PASSWORD`，否则读取本地配置中的 `app.initial-password`。截图保存在 Git 忽略的 `frontend/coverage/` 目录。构建项目时不会自动运行浏览器测试。

## 云端部署

[Docker Compose 配置](deploy/compose.yaml) 在一台服务器上运行三个服务。浏览器通过 HTTPS 访问 Nginx，后端和数据库端口仅在容器网络内使用。

| 服务 | 作用 | 访问方式 |
| --- | --- | --- |
| `web` | Nginx 提供 Vue 静态页面、处理 HTTPS 并转发接口请求 | 对外开放 80 和 443 |
| `api` | Spring Boot 处理会话、活动、附件和报名 | Nginx 访问 `api:8085` |
| `db` | MySQL 8.4 保存业务数据 | 后端访问 `db:3306` |

### 准备部署文件

在开发电脑的项目根目录打开 PowerShell，分别构建前后端。

```powershell
cd backend
.\mvnw.cmd package
cd ..\frontend
npm ci
npm run build
cd ..
```

首次部署时在服务器上创建 `/opt/activity/`。构建成功后按下表上传文件，保留 Shell 脚本的 LF 换行符。

| 开发电脑上的文件 | 服务器上的位置 |
| --- | --- |
| [deploy/](deploy/) 中的脚本、模板、授权 SQL 和 Compose 配置 | 直接放在 `/opt/activity/` 下 |
| [database/schema.sql](database/schema.sql) | `/opt/activity/schema.sql` |
| `backend/target/activity-0.1.0.jar` | `/opt/activity/activity.jar` |
| `frontend/dist/` | `/opt/activity/dist/`，确保其中有 `index.html` |

无需上传本机数据库或 `application-local.properties`。不要把密码、`.env`、SSH 私钥或证书私钥提交到 Git。

### 首次启动与 HTTPS

本项目在带公网 IPv4 的 Ubuntu 24.04 服务器上部署。请先准备 Docker、Docker Compose、OpenSSL 和 systemd，并将 Certbot 5.11 安装到虚拟环境 `/opt/activity-certbot`。脚本会调用 `/opt/activity-certbot/bin/certbot`。确保公网可访问 TCP 80 和 443，且这两个端口未被其他服务占用。

在服务器上以 root 身份执行以下命令。将示例地址 `192.0.2.10` 替换为服务器的公网 IPv4，并在同一终端中继续操作。

```bash
cd /opt/activity
ip=192.0.2.10
bash bootstrap.sh "$ip"
docker compose ps
```

[bootstrap.sh](deploy/bootstrap.sh) 首次运行时在服务器的 `/opt/activity/.env` 中生成独立的数据库密码和管理员初始密码。MySQL 在空数据卷上依次执行建表和[授权脚本](deploy/grants.sql)。等 `db` 显示 `healthy`，并确认 `api` 和 `web` 均在运行。

[enable-tls.sh](deploy/enable-tls.sh) 会自动接受 Let's Encrypt 服务条款，使用公网 IP 申请短期证书，并配置每日两次的续签检查。确认同意条款后再执行。

```bash
bash enable-tls.sh "$ip"
systemctl list-timers activity-renew.timer --no-pager
curl -I "https://$ip/"
```

首页应返回 `200`。保留 80 端口供证书验证使用，其他 HTTP 请求会跳转到 HTTPS。续签成功后，[reload-tls.sh](deploy/reload-tls.sh) 会检查 Nginx 配置并重新加载证书。

### 云端验收

在浏览器中通过 HTTPS 访问服务器公网 IP。首次登录使用账号 `admin`，初始密码取自服务器 `.env` 中的 `ADMIN_INITIAL`。确认能进入管理工作台，刷新后仍保持登录，退出后再次刷新会回到登录页。请在非投屏环境下查看初始密码。

已上线的站点可用手机从宣传页进入报名页，使用虚构信息试报，然后回管理页点击“查询”确认人数。自动复测时，需在当前终端用环境变量临时提供云端管理员密码 `ADMIN_TEST_PASSWORD`，在 `frontend` 下执行 `node test-activities.mjs --server https://192.0.2.10`，将示例地址换成自己的服务器。云端测试会真实写入数据，只在自己的验收环境运行。

## 更新与停用

GitHub 推送和云端发布相互独立。每完成一项可用功能，先在本地测试并重新构建有改动的部分，再发布并通过公网复测。首次部署并启用 HTTPS 后，可以从项目根目录运行 [发布脚本](deploy/publish.ps1)。将示例 IP 和密钥路径替换为自己的配置，先核对服务器主机指纹并存入 SSH 的已知主机列表。

```powershell
.\deploy\publish.ps1 -Server 192.0.2.10 -IdentityFile "$HOME\.ssh\activity"
```

可选 `-InterfaceAlias WLAN` 指定出口网卡，`-PackageOnly` 只打包。脚本从已有的构建产物中选取 JAR、页面静态文件、Compose 配置和发布所需脚本与模板，通过 SSH 传输并校验摘要。[服务器脚本](deploy/publish.sh) 先备份旧版本到 `/opt/activity/backups/`，按需重建后端，验证接口后切换前端页面。切换过程出现错误时尝试恢复旧版本。后端重启后需要重新登录。

- 发布脚本不执行数据库迁移。已有数据库不会自动重跑 `schema.sql`。旧库若出现默认类型名称乱码，可在备份后核对并执行[修复脚本](database/migrations/001_fix_activity_type_encoding.sql)，它仅更新编号和原始字节均匹配的三条初始数据。
- 代码备份不包含业务数据库和用户上传文件。保留 `activity_mysql-data` 卷、`/opt/activity/.env` 和 `/opt/activity/uploads/`，变更数据前另行备份。勿用 `docker compose down -v` 清理运行中的项目。
- 若有其他站点共用 IP 证书，保留 `web`、80 端口、续签定时器和已有的证书重载钩子。临时暂停本项目的后端可在 `/opt/activity/` 执行 `docker compose stop api`。确认所有共用站点已迁走后，再考虑停用整套服务和证书续签。
