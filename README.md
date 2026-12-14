# 高校学生活动管理系统

目前支持管理员登录、查看当前账号、刷新后恢复会话和退出登录。[数据库脚本](database/schema.sql)已定义 8 张表。活动管理、宣传页、报名和签到功能待开发。

[本地运行](#本地运行) · [登录流程](#登录流程) · [本地验收](#本地验收) · [云端部署](#云端部署) · [更新与停用](#更新与停用)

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

## 本地验收

启动前后端后，在装有 Chrome 的电脑上从项目根目录运行以下命令。

```powershell
cd frontend
node test-login.mjs
```

[测试脚本](frontend/test-login.mjs) 优先读取环境变量 `ADMIN_TEST_PASSWORD`，否则读取本地配置中的 `app.initial-password`。测试覆盖匿名访问、缺少 CSRF 令牌、错误密码、成功登录、页面刷新、退出和旧会话失效，并检查手机宽度下的页面布局。截图保存在 Git 忽略的 `frontend/coverage/` 目录。构建项目时不会自动运行该脚本。

## 云端部署

[Docker Compose 配置](deploy/compose.yaml) 在一台服务器上运行三个服务。浏览器通过 HTTPS 访问 Nginx，后端和数据库端口仅在容器网络内使用。

| 服务 | 作用 | 访问方式 |
| --- | --- | --- |
| `web` | Nginx 提供 Vue 静态页面、处理 HTTPS 并转发接口请求 | 对外开放 80 和 443 |
| `api` | Spring Boot 处理登录和会话 | Nginx 访问 `api:8085` |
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

在服务器上创建 `/opt/activity/`。构建成功后按下表上传文件，保留 Shell 脚本的 LF 换行符。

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

## 更新与停用

推送到 GitHub 后，服务器不会自动更新。仅前后端代码有变化时，按以下步骤发布新版本。

1. 在开发电脑重新构建，确认成功后将新的 JAR 和 `dist/` 上传到服务器临时目录。
2. 在服务器的 `/opt/activity/` 中运行 `docker compose stop web api`，保留数据库运行。备份旧版 `activity.jar` 和 `dist/`，再用新版本替换，保持文件路径和读取权限不变。
3. 运行 `docker compose up -d --no-deps --force-recreate api web`，再用 `docker compose ps` 检查服务并重新验收登录。

数据库保存在 `activity_mysql-data` 卷中。更新时保留该卷和原有 `.env`。变更表结构前应先备份数据库，再执行对应的迁移 SQL。已有数据库不会自动重跑 `schema.sql`。

如需停用整套服务并释放端口，在 `/opt/activity/` 中执行 `docker compose stop`，同时用 `systemctl disable --now activity-renew.timer` 停止本项目的证书续签检查。需要保留数据时，请勿执行 `docker compose down -v`。
